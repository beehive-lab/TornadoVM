# Publishing a demo

## Before the first public push

- [ ] `check-demo.sh` passes on the committed state.
- [ ] `git log --format=%ae | sort -u` shows only addresses that may be public.
- [ ] `git grep -nE '/home/|/Users/|token|password'` finds nothing private.
- [ ] Every model, picture, film, font and data set has a licence that permits this use, and the README names it with its author.
      Works in the public domain are named too.
- [ ] Large models are downloaded at the first start from a pinned revision, and checked against a SHA-256. They are not in the repository.
- [ ] There is a `LICENSE`.
- [ ] What was not tested is written down, such as macOS with Metal.

## README

In this order:

1. The name, and two sentences: what you see, and why it is surprising.
2. One paragraph: all Java, in one process, with links to TornadoVM and the other libraries.
3. The GIF, with a text that describes it, and a link to the MP4.
4. **Run it:** the JBang command first, then from a clone. Say what is needed: Linux x86-64, NVIDIA driver, CUDA toolkit; and what is downloaded.
5. **Start faster with Leyden:** `./run.sh`, and a table of measured times with and without the cache.
6. **Try:** four or five things to do, the best one first.
7. **How it works:** short, with links to the source files.
8. **Tests**, **License** and credits.

Numbers come from measurements. Name the GPU.

## Recording

A script for `record.py`:

```python
SIZE = (1280, 860)

def act(page):
    box = page.locator('canvas').bounding_box()
    at = lambda x, y: (box['x'] + x * box['width'], box['y'] + y * box['height'])
    page.mouse.move(*at(.2, .3))
    page.mouse.down()
    for i in range(60):
        page.mouse.move(*at(.2 + .01 * i, .3 + .005 * i))
        page.wait_for_timeout(16)
    page.mouse.up()
    page.wait_for_timeout(3000)
```

- Record real sessions, with nothing else on the GPU. If a video is sped up, say so.
- Choose a window that shows the whole page; look at the bottom edge.
- Keep the GIF below 10 MB, or GitHub may not show it, and 10 to 25 seconds long. Best moment first.
- Look at the result before it is pushed.

A video plays inside a GitHub README only if it was uploaded through the GitHub website. For a file in the repository, show a GIF and link the MP4.

## The list of demos

New demos go into [Curated demos](https://github.com/beehive-lab/TornadoVM/discussions/1489): one table row with a link, one sentence, and the
JBang command. Always change the body that you have just fetched, never a saved copy, and only add your row:

```bash
gh api graphql -f query='{repository(owner:"beehive-lab",name:"TornadoVM"){discussion(number:1489){id body}}}'
```

then send the changed body with the `updateDiscussion` mutation, and fetch it again to compare. Without the right to edit it, reply with a link and one line.
