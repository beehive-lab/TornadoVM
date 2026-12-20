/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */
package uk.ac.manchester.tornado.tc.ir.tools;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import uk.ac.manchester.tornado.tc.ir.Diagnostic;
import uk.ac.manchester.tornado.tc.ir.IrModule;
import uk.ac.manchester.tornado.tc.ir.IrParseException;
import uk.ac.manchester.tornado.tc.ir.IrParser;
import uk.ac.manchester.tornado.tc.ir.IrPrinter;
import uk.ac.manchester.tornado.tc.ir.Verifier;
import uk.ac.manchester.tornado.tc.ir.analysis.DivergenceCheck;
import uk.ac.manchester.tornado.tc.ir.analysis.DominatorTree;
import uk.ac.manchester.tornado.tc.ir.analysis.PostDominatorTree;
import uk.ac.manchester.tornado.tc.ir.analysis.Uniformity;
import uk.ac.manchester.tornado.tc.ir.interp.Interpreter;
import uk.ac.manchester.tornado.tc.ir.interp.Memory;
import uk.ac.manchester.tornado.tc.ir.interp.Values;

/**
 * The {@code tc-ir} tool: reads TC-SSA text and prints it back (a round-trip), verifies it, or prints
 * analyses. Used by the lit tests and by the {@code tc} command-line interface.
 *
 * <pre>
 * tc-ir [options] &lt;file | -&gt;
 *   --verify                 run the verifier; on errors print them to stderr and exit 1
 *   --verify-diagnostics     compare parse/verifier errors with "expected-error" annotations
 *   --stage=pre-abi|post-abi verifier stage (default pre-abi)
 *   --dom                    print the dominator tree of every function
 *   --postdom                print the post-dominator tree of every function
 *   --uniformity             print which values and blocks can differ between threads
 *   --divergence             print convergent operations only some threads reach (TC-W4020)
 *   --run                    interpret the first function (or --fn=NAME) and print its result and arrays
 *   --arg=VALUE              an argument for --run, in parameter order: 7, 1.5, nan, 0x7fc00001, [1,2,3]
 *   --grid=N                 run threads 0..N-1 of a one-dimensional launch, one thread per work-group
 *   --no-loc                 do not print source locations
 * </pre>
 *
 * <p>Annotations for {@code --verify-diagnostics} are comments in the input, in MLIR's style:
 * {@code ; expected-error {{text}}} refers to its own line, {@code ; expected-error@+1 {{text}}}
 * to the next line, {@code @-1} to the previous one, {@code @*} to any line (for diagnostics on
 * blocks or functions). The text must occur in "code: message".</p>
 */
public final class IrTool {

    public record Result(int exitCode, String stdout, String stderr) {
    }

    private static final Pattern EXPECTED = Pattern.compile(";\\s*expected-error(?:@([+-]\\d+|\\*))?\\s*\\{\\{(.*?)\\}\\}");

    private static final int ANY_LINE = Integer.MIN_VALUE;

    private IrTool() {
    }

    /** Command-line entry point; reads standard input when the file is {@code -} or absent. */
    public static void main(String[] args) throws java.io.IOException {
        var stdin = new String(System.in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        var result = run(java.util.List.of(args), stdin);
        System.out.print(result.stdout());
        System.err.print(result.stderr());
        System.exit(result.exitCode());
    }

    public static Result run(List<String> args, String stdin) {
        boolean verify = false;
        boolean verifyDiagnostics = false;
        boolean dom = false;
        boolean postdom = false;
        boolean uniformity = false;
        boolean divergence = false;
        boolean run = false;
        var runArgs = new ArrayList<String>();
        String runFunction = null;
        long grid = 1;
        boolean locations = true;
        var stage = Verifier.Stage.PRE_ABI;
        String file = null;
        for (var arg : args) {
            switch (arg) {
                case "--verify" -> verify = true;
                case "--verify-diagnostics" -> verifyDiagnostics = true;
                case "--dom" -> dom = true;
                case "--postdom" -> postdom = true;
                case "--uniformity" -> uniformity = true;
                case "--divergence" -> divergence = true;
                case "--run" -> run = true;
                case "--no-loc" -> locations = false;
                case "--stage=pre-abi" -> stage = Verifier.Stage.PRE_ABI;
                case "--stage=post-abi" -> stage = Verifier.Stage.POST_ABI;
                default -> {
                    if (arg.startsWith("--arg=")) {
                        runArgs.add(arg.substring("--arg=".length()));
                        continue;
                    }
                    if (arg.startsWith("--fn=")) {
                        runFunction = arg.substring("--fn=".length());
                        continue;
                    }
                    if (arg.startsWith("--grid=")) {
                        grid = Long.parseLong(arg.substring("--grid=".length()));
                        continue;
                    }
                    if (arg.startsWith("-") && !arg.equals("-")) {
                        return new Result(2, "", "tc-ir: unknown option " + arg + "\n");
                    }
                    file = arg;
                }
            }
        }
        String text;
        try {
            text = file == null || file.equals("-") ? stdin : Files.readString(Path.of(file));
        } catch (IOException e) {
            return new Result(2, "", "tc-ir: cannot read " + file + ": " + e.getMessage() + "\n");
        }
        if (verifyDiagnostics) {
            return verifyDiagnostics(text, stage);
        }
        IrModule module;
        try {
            module = IrParser.parseModule(text);
        } catch (IrParseException e) {
            return new Result(1, "", e.diagnostic().render() + "\n");
        }
        if (verify) {
            var diagnostics = Verifier.verify(module, stage);
            if (!diagnostics.isEmpty()) {
                var err = new StringBuilder();
                diagnostics.forEach(d -> err.append(d.render()).append('\n'));
                return new Result(1, "", err.toString());
            }
        }
        if (dom) {
            return new Result(0, dominatorTrees(module), "");
        }
        if (postdom) {
            return new Result(0, postDominatorTrees(module), "");
        }
        if (uniformity) {
            return new Result(0, uniformity(module), "");
        }
        if (run) {
            return run(module, runFunction, runArgs, grid);
        }
        if (divergence) {
            var sb = new StringBuilder();
            for (var function : module.functions()) {
                DivergenceCheck.run(function).forEach(d -> sb.append(d.render()).append('\n'));
            }
            return new Result(0, sb.toString(), "");
        }
        return new Result(0, new IrPrinter(locations).printModule(module), "");
    }

    private static String dominatorTrees(IrModule module) {
        var sb = new StringBuilder();
        for (var function : module.functions()) {
            var printer = new IrPrinter(false);
            printer.printFunction(function);
            var tree = new DominatorTree(function);
            sb.append("dominators @").append(function.name()).append('\n');
            for (var block : function.blocks()) {
                sb.append("  ^").append(printer.blockName(block)).append(": ");
                if (!tree.isReachable(block)) {
                    sb.append("unreachable");
                } else {
                    sb.append("idom ").append(tree.immediateDominator(block).map(b -> "^" + printer.blockName(b)).orElse("-"));
                }
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    private static Result run(IrModule module, String name, List<String> texts, long grid) {
        var function = name == null ? module.functions().get(0)
                : module.functions().stream().filter(f -> f.name().equals(name)).findFirst().orElse(null);
        if (function == null) {
            return new Result(2, "", "tc-ir: no function @" + name + "\n");
        }
        var params = function.params();
        if (texts.size() != params.size()) {
            return new Result(2, "", "tc-ir: @" + function.name() + " takes " + params.size() + " arguments, " + texts.size() + " given\n");
        }
        var printer = new IrPrinter(false);
        printer.printFunction(function);
        var args = new ArrayList<Object>();
        for (int i = 0; i < params.size(); i++) {
            args.add(Values.parse(texts.get(i), params.get(i).type(), "%" + printer.name(params.get(i))));
        }
        var interpreter = new Interpreter(module);
        var sb = new StringBuilder();
        for (long t = 0; t < grid; t++) {
            var thread = Interpreter.Thread.of(new long[] { t, 0, 0 }, new long[] { grid, 1, 1 }, new long[] { 1, 1, 1 });
            var outcome = interpreter.run(function, args, thread, 10_000_000);
            var prefix = grid == 1 ? "" : "thread " + t + ": ";
            switch (outcome) {
                case Interpreter.Outcome.Returned(var value) -> {
                    if (value != null) {
                        sb.append(prefix).append("returned ").append(Values.format(value, function.returnType())).append('\n');
                    }
                }
                case Interpreter.Outcome.Trapped(var why, var at) -> sb.append(prefix).append("trapped: ").append(why).append("\n  at ").append(at).append('\n');
                case Interpreter.Outcome.Unsupported(var what, var at) -> sb.append(prefix).append("unsupported: ").append(what).append("\n  at ").append(at).append('\n');
                case Interpreter.Outcome.OutOfFuel f -> sb.append(prefix).append("out of fuel\n");
            }
        }
        for (int i = 0; i < params.size(); i++) {
            if (args.get(i) instanceof Memory.Ref ref) {
                sb.append(ref.block().name()).append(" = ").append(Values.formatBlock(ref.block())).append('\n');
            }
        }
        return new Result(0, sb.toString(), "");
    }

    private static String postDominatorTrees(IrModule module) {
        var sb = new StringBuilder();
        for (var function : module.functions()) {
            var printer = new IrPrinter(false);
            printer.printFunction(function);
            var tree = new PostDominatorTree(function);
            sb.append("post-dominators @").append(function.name()).append('\n');
            for (var block : function.blocks()) {
                sb.append("  ^").append(printer.blockName(block)).append(": ");
                if (!tree.reachesExit(block)) {
                    sb.append("no exit");
                } else {
                    sb.append("ipdom ").append(tree.immediatePostDominator(block).map(b -> "^" + printer.blockName(b)).orElse("-"));
                }
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    /** One line per block (the branch that limits which threads run it) and per value that is not uniform. */
    private static String uniformity(IrModule module) {
        var sb = new StringBuilder();
        for (var function : module.functions()) {
            var printer = new IrPrinter(false);
            printer.printFunction(function);
            var analysis = new Uniformity(function);
            sb.append("uniformity @").append(function.name()).append('\n');
            for (var block : function.blocks()) {
                sb.append("  ^").append(printer.blockName(block)).append(':');
                analysis.control(block).ifPresent(c -> sb.append(" control ").append(c.level().text()).append(" from ^")
                        .append(c.branch().block().map(printer::blockName).orElse("?")));
                sb.append('\n');
                for (var arg : block.args()) {
                    if (analysis.level(arg) != Uniformity.Level.UNIFORM) {
                        sb.append("    %").append(printer.name(arg)).append(": ").append(analysis.level(arg).text()).append('\n');
                    }
                }
                for (var inst : block.insts()) {
                    if (inst.producesValue() && analysis.level(inst) != Uniformity.Level.UNIFORM) {
                        sb.append("    %").append(printer.name(inst)).append(": ").append(analysis.level(inst).text()).append('\n');
                    }
                }
            }
        }
        return sb.toString();
    }

    private static Result verifyDiagnostics(String text, Verifier.Stage stage) {
        record Expected(int line, String text) {
        }
        var expected = new ArrayList<Expected>();
        var lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            var m = EXPECTED.matcher(lines[i]);
            while (m.find()) {
                if ("*".equals(m.group(1))) {
                    expected.add(new Expected(ANY_LINE, m.group(2)));
                } else {
                    int offset = m.group(1) == null ? 0 : Integer.parseInt(m.group(1));
                    expected.add(new Expected(i + 1 + offset, m.group(2)));
                }
            }
        }
        List<Diagnostic> actual;
        try {
            actual = Verifier.verify(IrParser.parseModule(text), stage);
        } catch (IrParseException e) {
            actual = List.of(e.diagnostic());
        }
        var err = new StringBuilder();
        var unmatched = new ArrayList<>(actual);
        for (var e : expected) {
            var hit = unmatched.stream().filter(d -> (e.line == ANY_LINE || d.line() == e.line) && (d.code() + ": " + d.message()).contains(e.text)).findFirst();
            if (hit.isPresent()) {
                unmatched.remove(hit.get());
            } else {
                err.append(e.line == ANY_LINE ? "any line" : "line " + e.line).append(": expected error '").append(e.text).append("' was not produced\n");
            }
        }
        for (var d : unmatched) {
            err.append("unexpected ").append(d.render()).append('\n');
        }
        return err.isEmpty() ? new Result(0, "", "") : new Result(1, "", err.toString());
    }
}
