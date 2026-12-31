#!/usr/bin/env python3
# Copyright (c) 2026, APT Group, Department of Computer Science,
# The University of Manchester.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
# http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

"""Records a running demo in Chrome at real speed, as an MP4 and a GIF.

    record.py <url> <output without extension> <script.py>

The script defines act(page), which plays the demo with Playwright, and may define warm(page), which runs before the
recording, and SIZE = (width, height). Needs ffmpeg, Chrome and `pip install playwright`.
"""
import base64
import os
import runpy
import subprocess
import sys
import tempfile

from playwright.sync_api import sync_playwright

CURSOR = """addEventListener('DOMContentLoaded', () => {
  const c = document.createElement('div');
  c.style.cssText = 'position:fixed;z-index:99999;width:18px;height:18px;margin:-9px;border-radius:50%;border:2px solid #fff;background:#fff5;pointer-events:none;left:-50px;box-shadow:0 0 6px #000';
  document.body.append(c);
  addEventListener('pointermove', e => { c.style.left = e.clientX + 'px'; c.style.top = e.clientY + 'px'; }, true);
})"""


def main(url, out, script):
    play = runpy.run_path(script)
    width, height = play.get('SIZE', (1280, 800))
    frames, problems = [], []
    with tempfile.TemporaryDirectory() as folder, sync_playwright() as p:
        browser = p.chromium.launch(channel='chrome', args=['--enable-gpu', '--ignore-gpu-blocklist'])
        page = browser.new_page(viewport={'width': width, 'height': height})
        page.add_init_script(CURSOR)
        page.on('pageerror', lambda e: problems.append(str(e)))
        page.on('console', lambda m: problems.append(m.text) if m.type == 'error' else None)
        page.goto(url)
        play.get('warm', lambda page: page.wait_for_timeout(2000))(page)
        session = page.context.new_cdp_session(page)

        def frame(event):
            name = f'{folder}/{len(frames):05}.jpg'
            with open(name, 'wb') as f:
                f.write(base64.b64decode(event['data']))
            frames.append((name, event['metadata']['timestamp']))
            session.send('Page.screencastFrameAck', {'sessionId': event['sessionId']})

        session.on('Page.screencastFrame', frame)
        session.send('Page.startScreencast', {'format': 'jpeg', 'quality': 92, 'everyNthFrame': 1})
        play['act'](page)
        session.send('Page.stopScreencast')
        browser.close()
        if len(frames) < 2:
            sys.exit('nothing moved on the page')
        with open(f'{folder}/list', 'w') as f:
            for (name, start), (_, end) in zip(frames, frames[1:]):
                f.write(f"file '{name}'\nduration {end - start:.4f}\n")
            f.write(f"file '{frames[-1][0]}'\n")
        source = ['ffmpeg', '-loglevel', 'error', '-y', '-f', 'concat', '-safe', '0', '-i', f'{folder}/list']
        subprocess.run(source + ['-vf', 'fps=30,crop=trunc(iw/2)*2:trunc(ih/2)*2,format=yuv420p', '-c:v', 'libx264', '-crf', '23', '-movflags', '+faststart', out + '.mp4'], check=True)
        gif = 'fps=10,scale=720:-1:flags=lanczos,split[a][b];[a]palettegen=max_colors=96[p];[b][p]paletteuse=dither=bayer:bayer_scale=4:diff_mode=rectangle'
        subprocess.run(source + ['-vf', gif, out + '.gif'], check=True)
    for kind, limit in (('mp4', 25), ('gif', 10)):
        size = os.path.getsize(f'{out}.{kind}') / 1e6
        print(f'{out}.{kind}: {size:.1f} MB' + (f', more than {limit} MB: shorten it, or fewer colours or frames' if size > limit else ''))
    print(f'{len(frames)} frames in {frames[-1][1] - frames[0][1]:.1f} s')
    if problems:
        sys.exit('errors on the page: ' + '; '.join(problems))


if __name__ == '__main__':
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    main(*sys.argv[1:])
