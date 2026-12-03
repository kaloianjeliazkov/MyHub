// Uploads one APK (optional) and rewrites myhub/index.html, the page Obtainium watches.
// The page links ONLY the newest APK: Obtainium sorts links alphabetically and takes the
// first one, so listing several would make it pick an old version.
import { put, list, del } from '@vercel/blob';
import fs from 'node:fs';

const [apkPath, version] = process.argv.slice(2);
if (apkPath) {
  const apk = await put(`myhub/MyHub-${version}.apk`, fs.readFileSync(apkPath), {
    access: 'public',
    addRandomSuffix: false,
    allowOverwrite: true,
    contentType: 'application/vnd.android.package-archive',
  });
  console.log('APK  ' + apk.url);
}

const { blobs } = await list({ prefix: 'myhub/MyHub-' });
const all = blobs
  .filter((b) => b.pathname.endsWith('.apk'))
  .sort((a, b) => new Date(b.uploadedAt) - new Date(a.uploadedAt));
// Keep only the newest 3 APKs (~20 MB each) so the free 1 GB Blob storage never fills up.
// Deleting is free on Vercel Blob.
const KEEP = 3;
const old = all.slice(KEEP).map((b) => b.url);
if (old.length) {
  await del(old);
  console.log(`Deleted ${old.length} old APK(s)`);
}
const latest = all[0];
const name = latest.pathname.split('/').pop();
const when = new Date(latest.uploadedAt).toISOString().slice(0, 16).replace('T', ' ');
const earlier = all.slice(1, KEEP).map((b) => b.pathname.split('/').pop().replace('.apk', '')).join(', ');
// One-tap "Add to Obtainium" with version extraction preset, so Obtainium compares the real
// version in the file name (1.112) with the installed one instead of tracking an APK hash.
const pageUrl = 'https://riratntmh9lbh59b.public.blob.vercel-storage.com/myhub/index.html';
const obtainiumApp = {
  id: 'dev.myhub',
  url: pageUrl,
  author: 'Kaloyan',
  name: 'MyHub',
  preferredApkIndex: 0,
  additionalSettings: JSON.stringify({
    versionExtractionRegEx: 'MyHub-([0-9]+\\.[0-9]+)',
    matchGroupToUse: '1',
  }),
  overrideSource: 'HTML',
};
const obtainiumLink = 'obtainium://app/' + encodeURIComponent(JSON.stringify(obtainiumApp));
const html = `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>MyHub releases</title>
<style>body{font:16px/1.5 system-ui,sans-serif;max-width:640px;margin:40px auto;padding:0 16px}small{color:#777}</style>
</head><body><h1>MyHub</h1>
<p>Latest: <a href="${latest.url}">${name}</a> <small>${when} UTC</small></p>
<p><a href="${obtainiumLink}">➕ Add to Obtainium</a> <small>(opens Obtainium with the right settings)</small></p>
<p><small>Or add this page in Obtainium with version regex <code>MyHub-([0-9]+\\.[0-9]+)</code>, match group 1.${earlier ? ' Previous: ' + earlier + '.' : ''}</small></p>
</body></html>`;
const page = await put('myhub/index.html', html, {
  access: 'public',
  addRandomSuffix: false,
  allowOverwrite: true,
  contentType: 'text/html; charset=utf-8',
  cacheControlMaxAge: 60,
});
console.log('PAGE ' + page.url + '  (latest: ' + name + ')');
