// Weekly email for Dream Body. Runs in YOUR Google account. Setup steps are in the README.
// Script properties: SECRET (required, a long word you choose), GEMINI_KEY (optional, adds AI comments).

function doPost(e) {
  try {
    const props = PropertiesService.getScriptProperties();
    const data = JSON.parse(e.postData.contents);
    if (!props.getProperty('SECRET') || data.secret !== props.getProperty('SECRET')) return reply({ok: false, error: 'wrong secret word'});
    delete data.secret;
    Object.keys(data.days).forEach(k => delete data.days[k].foods); // keeps the saved copy small
    props.setProperty('DATA', JSON.stringify(data));
    if (data.sendNow) sendWeekly();
    return reply({ok: true});
  } catch (err) {
    return reply({ok: false, error: String(err.message || err)});
  }
}

function reply(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}

// Run this once to get the email every Sunday evening.
function createWeeklyTrigger() {
  ScriptApp.getProjectTriggers().forEach(t => ScriptApp.deleteTrigger(t));
  ScriptApp.newTrigger('sendWeekly').timeBased().onWeekDay(ScriptApp.WeekDay.SUNDAY).atHour(19).create();
}

function sendWeekly() {
  const props = PropertiesService.getScriptProperties();
  const data = JSON.parse(props.getProperty('DATA') || 'null');
  if (!data || !data.email) return;
  const since = Utilities.formatDate(new Date(Date.now() - 6 * 864e5), Session.getScriptTimeZone(), 'yyyy-MM-dd');
  const keys = Object.keys(data.days).filter(k => k >= since).sort();
  const vals = f => keys.map(k => Number(data.days[k][f])).filter(v => v > 0);
  const avg = f => { const v = vals(f); return v.length ? Math.round(v.reduce((a, b) => a + b, 0) / v.length * 10) / 10 : 'not logged'; };
  const lines = [
    'Your last 7 days (days logged: ' + keys.length + ')',
    '',
    'Average weight: ' + avg('weight') + ' kg (goal ' + data.goal + ')',
    'Average steps: ' + avg('steps'),
    'Average sleep: ' + avg('sleep') + ' h',
    'Average resting heart rate: ' + avg('rhr'),
    'Average calories logged: ' + avg('kcal') + ' (target ' + data.kcal + ')',
    'Average protein: ' + avg('protein') + ' g',
    'Workouts: ' + (keys.map(k => ({'Gym A': 'Strength 1', 'Gym B': 'Strength 2'})[data.days[k].gym] || data.days[k].gym).filter(Boolean).join(', ') || 'none logged')
  ];
  keys.filter(k => data.days[k].m).forEach(k => lines.push('Measurements ' + k + ': ' + JSON.stringify(data.days[k].m)));
  const key = props.getProperty('GEMINI_KEY');
  if (key) {
    try {
      const res = UrlFetchApp.fetch('https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent', {
        method: 'post', contentType: 'application/json', headers: {'x-goog-api-key': key},
        payload: JSON.stringify({contents: [{parts: [{text: 'You are a supportive fitness coach. In under 120 plain words, no markdown, say what went well and give 3 actions for next week. Never advise under 1500 kcal. Missing data is not zero.\n' + lines.join('\n')}]}]})
      });
      lines.push('', 'Coach:', JSON.parse(res.getContentText()).candidates[0].content.parts.map(p => p.text || '').join(''));
    } catch (err) {
      lines.push('', '(The AI comment was not available this week.)');
    }
  }
  MailApp.sendEmail(data.email, 'Dream Body: your weekly summary', lines.join('\n'));
}
