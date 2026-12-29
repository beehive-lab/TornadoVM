---
name: tornadovm-demo
description: Create, check, record and publish a public demo built with TornadoVM - an interactive web page (Quarkus) whose Java runs on the GPU, started with one JBang command or with a Project Leyden AOT cache. Has a scaffold that runs, a clean-clone check and a screen recorder. Use when asked for a demo, showcase, sample app or example repository with TornadoVM, jitNN or jitLLM, when reviewing or repairing such a repository, when recording a GIF or video of one, or when adding one to the "Curated demos" discussion. For work on TornadoVM itself see the `tornadovm` skill.
---

# Making a TornadoVM demo

A demo is its own small repository. Somebody with an NVIDIA GPU runs one command, opens a page, and sees within ten
seconds something that they want to touch. It uses TornadoVM from Maven Central, never an SDK or a local build.

## 1. Start from the scaffold

```bash
.claude/skills/tornadovm-demo/scripts/new-demo.sh ~/repos/my-demo mydemo 8095 "My Demo: what it does, in Java on the GPU"
cd ~/repos/my-demo && ./run.sh
```

It runs as it is: rain on water that you can touch. Replace the parts, and keep the structure.

| File | Role |
|---|---|
| `Waves.java` | the kernels, and their per-thread work as plain static methods |
| `Pond.java` | the one thread that owns the GPU: plan, loop, pictures |
| `PondSocket.java`, `PondApi.java` | WebSocket for data; `/api/server`, `/api/status`, `/api/code` for facts |
| `Start.java` | time since the JVM started, and whether the AOT cache is in use |
| `Demo.java`, `jbang-catalog.json` | the JBang route: `jbang mydemo@<user>/<repository>` |
| `run.sh` | the Leyden route: builds, records the cache once, starts with it |
| `WavesTest.java` | the GPU against plain Java |

`Demo.java` lists every source, resource and dependency by hand. **Update it whenever you add a file or a dependency**;
Maven does not notice, only `check-demo.sh` does.

## 2. Choose an idea

- One sentence says it, and the first thing to do on the page is obvious.
- Something happens on its own at once. No empty page that waits for input.
- The visitor changes it live: draws, drags, cuts, plays. A chart of a benchmark is not a demo.
- The GPU is needed: it would crawl without one.
- The page is honest. Show measured times of this run, on this device, and what does not work so well.

Write a spike first, one JBang file without a page, and measure a step. If that is too slow or not impressive, change the idea.

## 3. Rules for the code

**Kernels**
- Use `KernelContext` with a `WorkerGrid`, not `@Parallel`.
- Put the work of one thread into a static method that takes the index. The kernel calls it with `context.globalIdx`,
  the test calls it in a loop.
- State stays on the GPU: `FIRST_EXECUTION` for what goes in once, `EVERY_EXECUTION` only for small inputs and the result.
- Keep shapes fixed. A new size means a new plan, and compiling takes seconds. Pad the input instead.

**Threads**
- One platform thread builds and runs all plans. HTTP and WebSocket threads only leave messages for it in fields.
- Catch `Throwable` on that thread: a missing GPU is an `Error`. Put its message into `/api/status`, and show it on the page.
- Rest when no page is open. Demos stay open in forgotten tabs.
- Take `WebSocketConnection` as a method parameter. An injected one is a proxy that fails on the GPU thread.
- No parallel streams in a static initialiser: they wait for a class that waits for them, and the demo hangs without an error.

**Start**
- `run.sh` passes `-XX:-EnableJVMCI`. GraalVM turns JVMCI on, and then only a part of the AOT cache is used.
- The cache covers the JVM and the framework. Kernels are still compiled for the GPU at each start; do not claim otherwise.
- Limit the GPU memory with `TornadoRuntimeProvider.setProperty(RuntimeFlags.DEVICE_MEMORY, bytes)` before the first plan, so that others can use the GPU as well.
- Listen on `127.0.0.1` only. Take the port from `PORT`.

**With jitNN**
- It records operations and runs them when a value is read. Read all results of a step together with
  `JitnnRuntime.sync(a, b)`: later steps reuse the buffers.
- Compare with its `reference` backend in a test.
- Save the weights of a long training often, and make it possible to resume.

## 4. Check it

```bash
./mvnw package                                                             # in the demo: the tests, on the GPU
.claude/skills/tornadovm-demo/scripts/check-demo.sh ~/repos/my-demo mydemo 8195   # both routes, from a clean clone
```

`check-demo.sh` clones what is **committed**, starts it by JBang and by `run.sh`, and fails if the GPU does not answer, if the
page is missing, if the cache is not used, or if there are errors in the log.

Then look at the page in a real browser and use everything on it. A page can pass both checks and still show nothing.

A test must be able to fail: two empty pictures are equal too, so check that something is in them.

For start times take the median of five starts with `run.sh` and five with `run.sh --plain`, with nothing else on the GPU, and name
the GPU and the JDK.

## 5. Record it

```bash
.claude/skills/tornadovm-demo/scripts/record.py http://localhost:8095 media/my-demo play.py
```

`play.py` defines `act(page)`, which plays the demo. See `references/publishing.md` for an example, the README and the video.

## 6. Publish it

Follow `references/publishing.md`: licences of models, pictures and data, README, visibility, and the
[Curated demos](https://github.com/beehive-lab/TornadoVM/discussions/1489) discussion.
**Publishing a repository or editing the discussion needs the user's consent.**
