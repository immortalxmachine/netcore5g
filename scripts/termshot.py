"""Render REAL terminal output to images for the README (no mock-ups).

  png  <text-file> <out.png> [title]   render a captured command transcript as a terminal window
  rec  <out.gif>                        run the demo commands live, record their output with
                                        timestamps, and play it back as an animated GIF

Both modes only draw text that the commands actually printed. Needs Pillow (installed with
matplotlib in analytics/.venv) and ffmpeg on PATH for the GIF palette step.
"""
import os
import shutil
import subprocess
import sys
import tempfile
import time

from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BG, FG, DIM, PROMPT, BAR = "#14161a", "#e6e6e3", "#8b8f98", "#7cc4ff", "#24272d"
FONT_PATHS = ["C:/Windows/Fonts/consola.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf"]
FONT = ImageFont.truetype(next(p for p in FONT_PATHS if os.path.exists(p)), 15)
# On Windows a bare "bash" can resolve to WSL; prefer Git Bash, which has curl and our scripts' tools.
BASH = next((b for b in ["C:/Program Files/Git/bin/bash.exe", "/bin/bash"] if os.path.exists(b)), "bash")
CW, LH, PAD, TOP = FONT.getbbox("M")[2], 20, 16, 34


def render(lines, title, cols=None, rows=None):
    """Draw a terminal window containing `lines`."""
    cols = cols or max([len(line) for line in lines] + [60])
    rows = rows or len(lines)
    img = Image.new("RGB", (PAD * 2 + cols * CW, TOP + PAD + rows * LH + PAD), BG)
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, img.width, TOP - 8], fill=BAR)
    for i, c in enumerate(["#ff5f57", "#febc2e", "#28c840"]):  # window buttons
        d.ellipse([12 + i * 20, 8, 24 + i * 20, 20], fill=c)
    d.text((80, 7), title, font=FONT, fill=DIM)
    for i, line in enumerate(lines[-rows:]):
        color = PROMPT if line.startswith("$") else (DIM if line.lstrip().startswith("#") else FG)
        d.text((PAD, TOP + PAD + i * LH), line, font=FONT, fill=color)
    return img


def png(src, out, title):
    lines = open(src, encoding="utf-8").read().rstrip("\n").expandtabs(4).split("\n")
    render(lines, title).save(out, optimize=True)
    print("wrote", out, os.path.getsize(out) // 1024, "KB")


# The demo: commands run for real against the local core (scripts/local-core.sh start).
DEMO = [
    "scripts/local-core.sh status",
    "curl -s -X POST localhost:8082/namf/v1/ue/register -H 'Content-Type: application/json' "
    "-d '{\"supi\":\"imsi-001010000000042\",\"gnbHost\":\"127.0.0.1\",\"gnbPort\":40000}' | python -m json.tool",
    "java -jar traffic-gen/target/traffic-gen.jar --mode amf --ues 20 --rate 2000 --duration 5 "
    "--out /tmp/demo-loadtest.json | grep -vE '^\\[traffic-gen\\] (gNB|deregistered)'",
    "curl -s -X POST localhost:8082/namf/v1/ue/imsi-001010000000042/deregister",
]


def record():
    """Run DEMO commands, returning [(seconds_since_start, line)]."""
    events, t0 = [], time.monotonic()
    for cmd in DEMO:
        shown = cmd if len(cmd) < 118 else cmd[:115] + "..."
        events.append((time.monotonic() - t0, "$ " + shown))
        p = subprocess.Popen([BASH, "-c", cmd.replace("/tmp/", tempfile.gettempdir().replace("\\", "/") + "/")],
                             cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
        for line in p.stdout:
            events.append((time.monotonic() - t0, line.rstrip("\n").expandtabs(4)[:120]))
        p.wait()
        events.append((time.monotonic() - t0, ""))
    return events


def rec(out):
    events = record()
    # Playback: real order and output; idle gaps longer than 1.5 s are shortened so the GIF stays <= 20 s.
    frames, last_t, play_t = [], 0.0, 0.0
    rows, cols = 30, 120
    tmp = tempfile.mkdtemp()
    shown = []
    for t, line in events:
        play_t += min(t - last_t, 1.5)
        last_t = t
        shown.append(line)
        frames.append((play_t, list(shown)))
    total = frames[-1][0] + 2.5
    scale = min(1.0, 18.0 / total)  # compress uniformly if still too long
    concat = []
    for i, (pt, lines) in enumerate(frames):
        f = os.path.join(tmp, f"f{i:04d}.png")
        render(lines, "NetCore5G demo (simulated traffic)", cols, rows).save(f)
        nxt = frames[i + 1][0] if i + 1 < len(frames) else pt + 2.5
        concat.append(f"file '{f}'\nduration {max((nxt - pt) * scale, 0.04):.3f}")
    concat.append(f"file '{f}'")  # ffmpeg concat needs the last file repeated
    lst = os.path.join(tmp, "list.txt")
    open(lst, "w").write("\n".join(concat).replace("\\", "/"))
    vf = "fps=10,scale=960:-1:flags=lanczos,split[a][b];[a]palettegen=max_colors=32[p];[b][p]paletteuse=dither=none"
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "concat", "-safe", "0", "-i", lst, "-vf", vf, out],
                   check=True)
    shutil.rmtree(tmp)
    print("wrote", out, os.path.getsize(out) // 1024, "KB,", f"{total * scale:.1f} s")


if __name__ == "__main__":
    if sys.argv[1] == "png":
        png(sys.argv[2], sys.argv[3], sys.argv[4] if len(sys.argv) > 4 else "terminal")
    elif sys.argv[1] == "rec":
        rec(sys.argv[2])
