package app.aura.home;

import android.Manifest;
import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * "From a phone or computer": what the code on the TV opens. The TV lets a phone or a computer on the
 * same Wi-Fi do what it won't let Aura do by itself (Fire OS since 7.6.6.9 and 8.1.0.3, or any TV
 * where the owner prefers a phone/PC), so the page hands over exactly that, for this TV: a file for
 * Windows, one line for a Mac or Linux, and copy-ready commands for a phone's ADB app. They only
 * grant permissions; Home is switched on by its owner, on the TV.
 */
final class SetupPage {
    static final String[] ROUTES = {"/setup", "/setup/state", "/setup/details", "/setup/aura-setup.cmd", "/setup/aura.sh"};
    private static final String TOOLS = "https://dl.google.com/android/repository/platform-tools-latest-";

    private SetupPage() {
    }

    /** Everything setup switches on, as one line for the TV's shell. A step this TV hasn't got doesn't stop the rest. */
    static String commands(Context c) {
        StringBuilder b = new StringBuilder();
        for (String[] step : Adb.setup(c, false)) b.append(step[1]).append("; ");
        return b.append("echo aura-ready").toString();
    }

    static byte[] state(Context c) {
        return ("{\"ready\":" + Compat.granted(c, Manifest.permission.WRITE_SECURE_SETTINGS) + "}").getBytes(StandardCharsets.UTF_8);
    }

    /** Live setup & permission checklist JSON polled by the phone/PC setup page. */
    static byte[] details(Context c) {
        List<Adb.PermStatus> items = Adb.audit(c);
        int ok = 0;
        JSONArray arr = new JSONArray();
        for (Adb.PermStatus ps : items) {
            if (ps.granted) ok++;
            try {
                arr.put(new JSONObject()
                        .put("id", ps.id)
                        .put("label", ps.label)
                        .put("granted", ps.granted));
            } catch (JSONException ignored) {
            }
        }
        try {
            JSONObject root = new JSONObject()
                    .put("ready", Compat.granted(c, Manifest.permission.WRITE_SECURE_SETTINGS))
                    .put("granted", ok)
                    .put("total", items.size())
                    .put("platform", Adb.platformLabel(c))
                    .put("fire", Trouble.fireTv(c))
                    .put("adbOn", Adb.debugging(c))
                    .put("homeHeld", HomeRole.held(c))
                    .put("items", arr);
            return root.toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException e) {
            return state(c);
        }
    }

    private static String portList() {
        StringBuilder b = new StringBuilder().append(Adb.PORT);
        for (int p : Adb.OEM_PORTS) b.append(' ').append(p);
        return b.toString();
    }

    /** For Windows: Google's own adb when there's none, port auto-probe (5555 + OEM ports or optional arg), then the commands. */
    static byte[] windows(Context c, String ip) {
        String ports = portList();
        return String.join("\r\n",
                "@echo off",
                "setlocal enabledelayedexpansion",
                "title Aura TV Setup (" + Adb.platformLabel(c) + ")",
                "set \"IP=" + ip + "\"",
                "set \"PORTS=" + ports + "\"",
                "if not \"%~1\"==\"\" set \"PORTS=%~1\"",
                "set \"TV=\"",
                "set \"ADB=adb\"",
                "set \"DIR=%TEMP%\\aura-setup\"",
                "where adb >nul 2>nul && goto ask",
                "set \"ADB=%DIR%\\platform-tools\\adb.exe\"",
                "if exist \"%ADB%\" goto ask",
                "echo Getting Google's Android platform tools (about 8 MB)...",
                "if not exist \"%DIR%\" mkdir \"%DIR%\"",
                "curl.exe -fL -o \"%DIR%\\tools.zip\" " + TOOLS + "windows.zip || goto notools",
                "tar.exe -xf \"%DIR%\\tools.zip\" -C \"%DIR%\" || goto notools",
                ":ask",
                "echo.",
                "echo Connecting to %IP% (" + Adb.platformLabel(c) + ")...",
                "echo Look at the TV now: tick \"Always allow\", then choose OK.",
                "set /a N=0",
                ":try",
                "for %%P in (%PORTS%) do (",
                "  \"%ADB%\" connect %IP%:%%P >nul 2>nul",
                "  \"%ADB%\" -s %IP%:%%P get-state 2>nul | findstr /b device >nul && (",
                "    set \"TV=%IP%:%%P\"",
                "    goto in",
                "  )",
                ")",
                "set /a N+=1",
                "if %N% geq 45 goto noanswer",
                "ping -n 3 127.0.0.1 >nul",
                "goto try",
                ":in",
                "echo Connected to !TV!. Granting Aura TV permissions...",
                "\"%ADB%\" -s !TV! shell \"" + commands(c).replace("%", "%%") + "\" 2>nul | findstr aura-ready >nul || goto noanswer",
                "\"%ADB%\" disconnect !TV! >nul 2>nul",
                "echo.",
                "echo Done. Go back to your TV.",
                "goto end",
                ":notools",
                "echo Couldn't get the tools. Is this computer online?",
                "goto end",
                ":noanswer",
                "echo The TV didn't answer. Check that ADB / USB debugging is ON and this PC is on the same Wi-Fi, then run again.",
                "echo Tip: For Android 11+ Wireless Debugging, pass the port: aura-setup.cmd PORT",
                ":end",
                "echo.",
                "pause",
                "").getBytes(StandardCharsets.UTF_8);
    }

    /** The same for a Mac or Linux, probing 5555 + OEM ports (or optional port argument). */
    static byte[] unix(Context c, String ip) {
        String ports = portList();
        return String.join("\n",
                "IP=" + ip,
                "PORTS=\"${1:-" + ports + "}\"",
                "TV=",
                "ADB=adb",
                "if ! command -v adb >/dev/null 2>&1; then",
                "  DIR=\"${TMPDIR:-/tmp}/aura-setup\"; ADB=\"$DIR/platform-tools/adb\"",
                "  if [ ! -x \"$ADB\" ]; then",
                "    case \"$(uname -s)\" in Darwin) OS=darwin;; *) OS=linux;; esac",
                "    echo \"Getting Google's Android platform tools...\"",
                "    mkdir -p \"$DIR\" && curl -fL -o \"$DIR/tools.zip\" \"" + TOOLS + "$OS.zip\" && unzip -qo \"$DIR/tools.zip\" -d \"$DIR\" \\",
                "      || { echo \"Couldn't get the tools. Is this computer online?\"; exit 1; }",
                "  fi",
                "fi",
                "echo; echo \"Connecting to $IP (" + Adb.platformLabel(c) + ")...\"",
                "echo 'Look at the TV now: tick \"Always allow\", then choose OK.'",
                "N=0",
                "while [ -z \"$TV\" ]; do",
                "  for P in $PORTS; do",
                "    \"$ADB\" connect \"$IP:$P\" >/dev/null 2>&1",
                "    if [ \"$(\"$ADB\" -s \"$IP:$P\" get-state 2>/dev/null </dev/null)\" = device ]; then",
                "      TV=\"$IP:$P\"",
                "      break",
                "    fi",
                "  done",
                "  [ -n \"$TV\" ] && break",
                "  N=$((N+1))",
                "  [ $N -ge 45 ] && { echo \"The TV didn't answer. Check that ADB / USB debugging is ON and this computer is on the same Wi-Fi, then run again.\"; exit 1; }",
                "  sleep 2",
                "done",
                "echo \"Connected to $TV. Granting Aura TV permissions...\"",
                "\"$ADB\" -s \"$TV\" shell '" + commands(c).replace("'", "'\\''") + "' </dev/null >/dev/null 2>&1",
                "\"$ADB\" disconnect \"$TV\" >/dev/null 2>&1",
                "echo; echo 'Done. Go back to your TV.'",
                "").getBytes(StandardCharsets.UTF_8);
    }

    /** {@code link}: this page's own address, as the TV shows it. */
    static byte[] html(Context c, String ip, String link) {
        boolean fire = Trouble.fireTv(c);
        boolean homeHeld = HomeRole.held(c);
        String platform = Drop.esc(Adb.platformLabel(c));
        String doneAction = Drop.esc(c.getString(homeHeld ? R.string.start_watching : R.string.home_activate)).replace("'", "’");
        StringBuilder what = new StringBuilder();
        for (String[] step : Adb.setup(c, false)) {
            if (what.indexOf(step[0]) < 0) what.append(what.length() > 0 ? " · " : "").append(step[0]);
        }
        String tvPrep = fire
                ? "<div class=\"card\"><div class=\"k\">ON YOUR FIRE TV FIRST <span id=\"adbst\" class=\"tag\">Checking ADB…</span></div>"
                + "<ol><li>Open <b>My Fire TV → About</b> and click your Fire TV name <b>7 times</b> to unlock Developer Options.</li>"
                + "<li>Open <b>Developer Options</b> and switch <b>ADB Debugging</b> to <b>ON</b>.</li>"
                + "<li>Run the option below for your device, then tick <b>Always allow</b> and press <b>OK</b> on your TV.</li></ol></div>"
                : "<div class=\"card\"><div class=\"k\">ON YOUR " + platform.toUpperCase(java.util.Locale.ROOT) + " FIRST <span id=\"adbst\" class=\"tag\">Checking ADB…</span></div>"
                + "<ol><li>Open <b>Settings → System → About</b> and click <b>Android TV OS build 7 times</b>.</li>"
                + "<li>Open <b>Developer options</b> and switch on <b>USB debugging</b> (or <b>Network debugging</b>).</li>"
                + "<li>Run the option below, then tick <b>Always allow</b> and press <b>OK</b> on your TV.</li></ol></div>";
        String body = "<style>"
                + "ol{padding-left:20px;margin:0}li{margin:0 0 8px;line-height:1.45}.box{display:none}"
                + ".card{padding:15px 16px;border-radius:18px;margin:0 0 16px;background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.13)}"
                + ".k{font-size:11px;letter-spacing:.12em;font-weight:700;color:rgba(255,255,255,.65);margin:0 0 10px;display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap}"
                + ".tag{font-size:11px;letter-spacing:0;padding:3px 9px;border-radius:999px;background:rgba(255,255,255,.1);color:#fff;font-weight:600}"
                + ".tag.ok{background:rgba(123,224,168,.2);color:#8fe3a6}"
                + "pre{white-space:pre-wrap;word-break:break-all;margin:10px 0 0;padding:12px 14px;border-radius:14px;background:rgba(0,0,0,.32);"
                + "border:1px solid rgba(255,255,255,.14);font:12.5px/1.45 ui-monospace,Menlo,Consolas,monospace;max-height:132px;overflow:auto}"
                + "#live{padding:14px 16px;border-radius:18px;margin:0 0 14px;background:rgba(255,255,255,.08);border:1px solid rgba(255,255,255,.16);font-weight:650}"
                + "#live.ok{border-color:#7be0a8;background:rgba(123,224,168,.12);color:#8fe3a6}"
                + "#chips{display:flex;flex-wrap:wrap;gap:7px;margin:0 0 18px}"
                + ".chip{font-size:12px;padding:5px 10px;border-radius:999px;background:rgba(255,255,255,.07);border:1px solid rgba(255,255,255,.12);color:rgba(255,255,255,.72)}"
                + ".chip.ok{background:rgba(123,224,168,.16);border-color:rgba(123,224,168,.45);color:#9ef0ba}"
                + ".tabs{display:flex;gap:8px;margin:0 0 16px}"
                + ".tabs button{flex:1;padding:11px 4px;border-radius:14px;border:1px solid rgba(255,255,255,.18);background:none;color:#fff;font:600 14px inherit;cursor:pointer}"
                + ".tabs .on{background:#fff;color:#0b0e16}"
                + ".row{display:flex;gap:8px;align-items:center;margin-top:8px}.row pre{flex:1;margin:0}.sm{padding:11px 14px;border-radius:14px;border:0;background:#fff;color:#0b0e16;font:600 13px inherit;cursor:pointer;white-space:nowrap}"
                + ".note{margin-top:20px;font-size:13px;line-height:1.5;color:rgba(255,255,255,.68)}</style>"
                + "<div id=\"live\">Connected to your " + platform + " · Ready when you are.</div>"
                + "<div id=\"chips\"></div>"
                + tvPrep
                + "<div class=\"tabs\"><button data-t=\"win\">Windows</button><button data-t=\"mac\">Mac · Linux</button><button data-t=\"tel\">Android Phone</button></div>"
                + "<div class=\"box\" id=\"win\"><ol>"
                + "<li>Download and double-click <b>aura-setup.cmd</b> (if Windows asks, choose <b>More info → Run anyway</b>).</li>"
                + "<li>It automatically downloads Google's ADB tool if needed and finds your TV on this Wi-Fi.</li>"
                + "<li>On the TV, tick <b>Always allow</b>, then press <b>OK</b>.</li></ol>"
                + "<a class=\"b\" href=\"setup/aura-setup.cmd\" download>Download aura-setup.cmd</a></div>"
                + "<div class=\"box\" id=\"mac\"><ol>"
                + "<li>Copy this one-line command, paste it into Terminal, and press Enter.</li>"
                + "<li>On the TV, tick <b>Always allow</b>, then press <b>OK</b>.</li></ol>"
                + "<pre id=\"c1\">curl -s " + link + "/aura.sh | sh</pre><button class=\"b\" style=\"border:0\" data-c=\"c1\">Copy command</button></div>"
                + "<div class=\"box\" id=\"tel\"><ol>"
                + "<li>Install <b>atvTools</b>, <b>Bugjaeger</b>, or <b>Remote ADB Shell</b> on your Android phone.</li>"
                + "<li>Connect to your TV address below and accept <b>Always allow</b> on your TV:</li></ol>"
                + "<div class=\"row\"><pre id=\"cIp\">" + Drop.esc(ip) + ":" + Adb.PORT + "</pre><button class=\"sm\" data-c=\"cIp\">Copy IP</button></div>"
                + "<p style=\"margin:14px 0 6px\">Then paste &amp; run this command in the app's ADB shell:</p>"
                + "<pre id=\"c2\">" + Drop.esc(commands(c)) + "</pre><button class=\"b\" style=\"border:0\" data-c=\"c2\">Copy permissions command</button>"
                + "<p class=\"note\" style=\"margin-top:16px\">Have a PC or Mac nearby? Open this address there for one-click setup:</p>"
                + "<div class=\"row\"><pre id=\"c0\">" + link + "</pre><button class=\"sm\" data-c=\"c0\">Copy link</button></div></div>"
                + "<p class=\"note\"><b>Unlocks:</b> " + Drop.esc(what.toString()) + ".<br>"
                + (homeHeld ? "Runs locally on your Wi-Fi — nothing leaves your TV."
                : "Home itself stays untouched until you choose “" + doneAction + "” on your TV. Runs locally on your Wi-Fi — nothing leaves your TV.") + "</p>";
        String js = "const q=x=>document.querySelectorAll(x),show=t=>{q('.box').forEach(b=>b.style.display=b.id==t?'block':'none');"
                + "q('.tabs button').forEach(b=>b.className=b.dataset.t==t?'on':'')};q('.tabs button').forEach(b=>b.onclick=()=>show(b.dataset.t));"
                + "const u=navigator.userAgent;show(/Android|iPhone|iPad/.test(u)?'tel':/Windows/.test(u)?'win':'mac');"
                + "const cp=async(txt,btn)=>{const orig=btn.dataset.o||(btn.dataset.o=btn.textContent);let ok=false;"
                + "if(navigator.clipboard&&window.isSecureContext){try{await navigator.clipboard.writeText(txt);ok=true}catch(e){}}"
                + "if(!ok){const ta=document.createElement('textarea');ta.value=txt;ta.style.position='fixed';ta.style.opacity='0';document.body.appendChild(ta);ta.select();try{ok=document.execCommand('copy')}catch(e){}document.body.removeChild(ta)}"
                + "btn.textContent=ok?'Copied ✓':'Select & copy';setTimeout(()=>btn.textContent=orig,1800)};"
                + "q('[data-c]').forEach(b=>b.onclick=()=>cp(document.getElementById(b.dataset.c).textContent,b));"
                + "const look=async()=>{try{const r=await fetch('setup/details');const j=await r.json();"
                + "if(typeof adbst!=='undefined'&&adbst){adbst.className='tag'+(j.adbOn?' ok':'');adbst.textContent=j.adbOn?'✓ ADB ON':'Turn on ADB'}"
                + "if(j.items&&chips){chips.innerHTML=j.items.map(i=>'<span class=\"chip'+(i.granted?' ok':'')+'\">'+(i.granted?'✓ ':'○ ')+i.label+'</span>').join('')}"
                + "if(j.ready){live.className='ok';live.textContent='✓ '+j.granted+' of '+j.total+' permissions granted! On your TV, choose “" + doneAction + "”.';if(j.granted>=j.total)return}"
                + "else{live.textContent=j.platform+' connected · '+j.granted+' of '+j.total+' permissions active.'}}"
                + "catch(e){if(live.className!='ok')live.textContent='The TV has left this page. Open it again there.'}setTimeout(look,2000)};look();";
        return Drop.page("Set up Aura on " + platform, "One quick step on your home Wi-Fi — about two minutes.", body, js);
    }
}
