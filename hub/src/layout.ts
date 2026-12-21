import { h, Raw } from "./lib";

export const CSS = `
:root{color-scheme:dark;--bg:#000;--surface:#1c1c1e;--surface-2:#2c2c2e;--line:#38383a;
--text:#f5f5f7;--text-2:#a1a1a6;--text-3:#6e6e73;--accent:#0a84ff;--danger:#ff453a;--ok:#30d158;
--signups:#338ced;--opens:#00a888}
*{box-sizing:border-box}
html{-webkit-text-size-adjust:100%}
body{margin:0;background:var(--bg);color:var(--text);
font:15px/1.5 -apple-system,BlinkMacSystemFont,"SF Pro Text","Segoe UI",Roboto,"Helvetica Neue",Arial,sans-serif;
-webkit-font-smoothing:antialiased}
a{color:var(--accent);text-decoration:none}
a:hover{text-decoration:underline}
h1{font-size:28px;font-weight:600;letter-spacing:-.02em;margin:0 0 24px}
h2{font-size:17px;font-weight:600;margin:0 0 12px}
p{margin:0 0 12px}
.muted{color:var(--text-2)}
.small{font-size:13px}
.wrap{max-width:1040px;margin:0 auto;padding:0 24px}
.narrow{max-width:520px;margin:12vh auto;padding:0 24px}
.prose{max-width:640px;margin:64px auto;padding:0 24px}
.prose h2{margin-top:28px}
.prose ul{padding-left:20px;margin:0 0 12px}
.prose li{margin:4px 0}
.prose .sig{margin-top:32px}

header.top{border-bottom:1px solid var(--surface-2);margin-bottom:40px}
header.top .wrap{display:flex;align-items:center;gap:28px;height:56px}
.brand{font-weight:600;color:var(--text);letter-spacing:-.01em;white-space:nowrap}
.brand:hover{text-decoration:none}
nav.tabs{display:flex;gap:20px;flex:1}
nav.tabs a{color:var(--text-2);font-size:14px}
nav.tabs a[aria-current=page]{color:var(--text)}
nav.tabs a:hover{color:var(--text);text-decoration:none}
header.top form{margin:0}

.stats{display:grid;grid-template-columns:repeat(4,1fr);gap:12px;margin-bottom:12px}
.stat{background:var(--surface);border-radius:14px;padding:18px 20px}
.stat .n{font-size:32px;font-weight:600;letter-spacing:-.02em;line-height:1.1;font-variant-numeric:tabular-nums}
.stat .l{color:var(--text-2);font-size:13px;margin-top:6px}
.card{background:var(--surface);border-radius:14px;padding:20px 22px;margin-bottom:12px}
.chart-head{display:flex;justify-content:space-between;align-items:baseline;margin-bottom:8px}
.chart-head h2{margin:0;font-size:15px;display:flex;align-items:center;gap:8px}
.swatch{display:inline-block;width:10px;height:10px;border-radius:3px}
.swatch.signups{background:var(--signups)}
.swatch.opens{background:var(--opens)}
svg.chart{display:block;width:100%;height:auto}
svg.chart text{fill:var(--text-3);font-size:11px;font-family:inherit;font-variant-numeric:tabular-nums}
svg.chart .base{stroke:var(--line);stroke-width:1}
svg.chart .grid{stroke:var(--surface-2);stroke-width:1}
svg.chart .bar.signups{fill:var(--signups)}
svg.chart .bar.opens{fill:var(--opens)}
svg.chart .hit{fill:transparent}
svg.chart g.day:hover .hit{fill:rgba(255,255,255,.05)}

input,textarea,select{font:inherit;color:var(--text);background:var(--surface-2);border:1px solid transparent;
border-radius:10px;padding:9px 12px;width:100%;outline:none}
input:focus,textarea:focus{border-color:var(--accent)}
textarea{resize:vertical;min-height:84px}
label{display:block;font-size:13px;color:var(--text-2);margin:0 0 6px}
.field{margin-bottom:16px}
.row{display:grid;grid-template-columns:1fr 1fr;gap:12px}
.hint{font-size:12px;color:var(--text-3);margin-top:4px}
button,.button{font:inherit;font-size:14px;font-weight:500;border:0;border-radius:10px;padding:8px 16px;cursor:pointer;
background:var(--accent);color:#fff;display:inline-block}
button.plain,.button.plain{background:var(--surface-2);color:var(--text)}
button.link{background:none;color:var(--text-2);padding:0;font-size:14px}
button.link:hover{color:var(--text)}
button.danger{background:var(--danger)}
.actions{display:flex;gap:8px;align-items:center;margin-top:4px}

.note{border-radius:10px;padding:10px 14px;margin-bottom:16px;font-size:14px;background:var(--surface-2)}
.note.err{color:#ffb4ae}
.note.ok{color:#a6f0b9}

.toolbar{display:flex;gap:8px;align-items:center;margin-bottom:16px}
.toolbar form{display:flex;gap:8px;flex:1;margin:0}
.toolbar input{max-width:360px}
table{width:100%;border-collapse:collapse;font-size:14px}
th{text-align:left;font-weight:500;color:var(--text-2);font-size:13px;padding:0 12px 10px 0;border-bottom:1px solid var(--surface-2)}
td{padding:10px 12px 10px 0;border-bottom:1px solid var(--surface-2);vertical-align:top;white-space:nowrap}
td.email{white-space:normal;word-break:break-all}
td.num,th.num{font-variant-numeric:tabular-nums}
tr:last-child td{border-bottom:0}
.tag{font-size:12px;color:var(--text-3)}
details.del summary{list-style:none;cursor:pointer;color:var(--text-3);font-size:13px}
details.del summary::-webkit-details-marker{display:none}
details.del summary:hover{color:var(--danger)}
details.del[open] summary{margin-bottom:6px}
details.del button{font-size:13px;padding:5px 10px}
.pager{display:flex;justify-content:space-between;align-items:center;margin-top:16px;font-size:14px}
.pager .links{display:flex;gap:16px}
.disabled{color:var(--text-3)}
.empty{color:var(--text-2);padding:24px 0}
pre{background:var(--surface-2);border-radius:10px;padding:12px 14px;font:12px/1.5 ui-monospace,SFMono-Regular,Menlo,monospace;
color:var(--text-2);overflow:auto;margin:0;white-space:pre-wrap;word-break:break-word}
footer.foot{margin-top:48px;margin-bottom:32px;color:var(--text-3);font-size:12px}
@media (max-width:720px){.stats{grid-template-columns:1fr 1fr}.row{grid-template-columns:1fr}
header.top .wrap{flex-wrap:wrap;height:auto;padding-top:14px;padding-bottom:12px;row-gap:10px}
header.top form{margin-left:auto}nav.tabs{order:3;flex-basis:100%;gap:18px}td.hide-sm,th.hide-sm{display:none}}
`;

export function page(title: string, body: Raw, opts: { bodyClass?: string } = {}): Raw {
  return h`<!doctype html>
<html lang="en"><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex">
<title>${title}</title>
<link rel="stylesheet" href="/assets/hub.css">
</head><body${opts.bodyClass ? h` class="${opts.bodyClass}"` : ""}>
${body}
</body></html>`;
}
