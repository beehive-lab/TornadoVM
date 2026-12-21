"use strict";

const get = (id) => document.getElementById(id);
const revision = "f0cecca32098b257448870510f16ae3728b2c4b5";
const tasks = {
  mandelbrot: ["", "Writes mandelbrot.png in the current directory. Choose a fresh folder to avoid a filename clash."],
  demo: ["", "Checks 786,432 pixels against single-thread Java and prints first and warm timings."],
  doctor: ["", "Lists visible GPUs by backend and device number. Run the blur to confirm kernel execution."],
  benchmark: [" --output result.json", "Creates result.json with four checked workloads. Nothing is uploaded. Review the hardware details before sharing."],
  starter: [" my-gpu-app", "In the new my-gpu-app directory, use JDK 25 and run mvn -q compile exec:exec."],
};
const shapes = {
  blur: "786,432 grayscale pixels with a three-pixel border.",
  matmul: "Two 384 × 384 integer matrices, multiplied using three loops.",
  similarity: "32,768 dot products with a 256-element query vector.",
  monteCarlo: "65,536 streams with 128 random points each.",
};

function updateCommand() {
  const action = get("action").value;
  const [extra, tip] = tasks[action];
  get("command").textContent = "jbang " + action + "@beehive-lab/jbang-catalog/" + revision + extra;
  get("tip").textContent = tip;
  get("copy").textContent = "Copy";
}

async function copyCommand() {
  const target = get("command");
  try {
    await navigator.clipboard.writeText(target.textContent);
    get("copy").textContent = "Copied";
  } catch {
    const range = document.createRange();
    range.selectNodeContents(target);
    target.focus();
    const selection = window.getSelection();
    selection.removeAllRanges();
    selection.addRange(range);
    get("copy").textContent = "Selected";
    get("tip").textContent = "The command is selected. Use your browser’s Copy action or press Ctrl+C or ⌘C.";
  }
}

function median(values) {
  const sorted = [...values].sort((a, b) => a - b);
  return sorted[Math.floor(sorted.length / 2)];
}

function updateTimes() {
  const key = get("device").value;
  const workload = get("kernel").value;
  const measured = measurements[key].results.find((r) => r.workload === workload);
  const warm = get("warm").getAttribute("aria-pressed") === "true";
  const cpu = warm ? median(measured.cpuNs) : measured.cpuFirstNs;
  const gpu = warm ? median(measured.gpuNs) : measured.gpuFirstNs;
  const longest = Math.max(cpu, gpu);
  const ratio = longest / Math.min(cpu, gpu);
  get("shape").textContent = shapes[workload];
  for (const [id, value] of [["cpu", cpu], ["gpu", gpu]]) {
    get(id).textContent = (value / 1e6).toFixed(3) + " ms";
    get(id + "-bar").style.width = (100 * value / longest) + "%";
  }
  get("factor").textContent = ratio.toFixed(ratio < 1.1 ? 2 : 1) + "×";
  get("factor").style.color = cpu > gpu ? "var(--teal)" : "#264984";
  const winner = cpu > gpu ? "GPU speedup over single-thread Java" : "CPU speedup over the GPU";
  get("reading").textContent = winner + (warm ? " for the median warm run." : " on the first call.");
  get("raw").href = "https://github.com/beehive-lab/jbang-catalog/blob/" + revision +
    "/challenge/results/reference/" + key + ".json";
}

get("action").addEventListener("change", updateCommand);
get("copy").addEventListener("click", copyCommand);
get("device").addEventListener("change", updateTimes);
get("kernel").addEventListener("change", updateTimes);
for (const id of ["first", "warm"]) {
  get(id).addEventListener("click", () => {
    get("first").setAttribute("aria-pressed", String(id === "first"));
    get("warm").setAttribute("aria-pressed", String(id === "warm"));
    updateTimes();
  });
}
updateCommand();
updateTimes();
