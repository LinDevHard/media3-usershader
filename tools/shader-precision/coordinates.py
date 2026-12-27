#!/usr/bin/env python3
"""Fails when reduced precision can reach a texture coordinate, an image position, an index or a condition.

Compiles each compute shader with glslang and follows every coordinate, index, condition and argument
of a function with a jump, such as step, in the SPIR-V backwards, through variables too. The modes in
<dump> may not carry RelaxedPrecision there more often than high/ does: a shader may lower values itself,
and unpackHalf2x16 always returns mediump.
Needs glslangValidator and spirv-dis. Usage: coordinates.py <dump>, see README.md.
"""
import re
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

# The compiler here offers the extension, GLES drivers do not. Shaders switch types on it.
FLOAT16 = "GL_EXT_shader_explicit_arithmetic_types_float16"
INSTRUCTION = re.compile(r"\s*(?:(%\w+) = )?(Op\w+)(.*)")
IMAGE = re.compile(r"OpImage(Sample|Fetch|Gather|Read|Write|TexelPointer|Dref)")
# Rounding just below or above a threshold changes the result of these by a whole step.
JUMPS = {"Round", "RoundEven", "Trunc", "FSign", "Floor", "Ceil", "Fract", "Step"}


def disassemble(text):
    text = re.sub(rf"#extension {FLOAT16}[^\n]*", "", text).replace(FLOAT16, "NO_FLOAT16")
    with tempfile.TemporaryDirectory() as directory:
        source, binary = Path(directory, "shader.comp"), Path(directory, "shader.spv")
        source.write_text(text)
        built = subprocess.run(
            ["glslangValidator", "-G", "--aml", "--amb", "-S", "comp", source, "-o", binary],
            capture_output=True, text=True)
        if built.returncode:
            raise ValueError(next((l for l in (built.stdout + built.stderr).splitlines() if "ERROR" in l), "glslang failed"))
        return subprocess.run(["spirv-dis", "--no-color", binary], capture_output=True, text=True, check=True).stdout


def inspect(assembly):
    """Returns the number of relaxed values and the relaxed ids that reach a position or a condition."""
    relaxed, defined, stores, calls, parameters, returns = set(), {}, {}, [], {}, {}
    roots, function = [], None
    for line in assembly.splitlines():
        match = INSTRUCTION.match(line)
        if not match:
            continue
        result, op, rest = match.groups()
        ids = re.findall(r"%\w+", rest)
        if op in ("OpDecorate", "OpMemberDecorate"):
            if "RelaxedPrecision" in rest:
                relaxed.add(ids[0])
            continue
        if result:
            # The first operand of a result is its type.
            defined[result] = (op, ids[1:])
        if op == "OpFunction":
            function, parameters[result], returns[result] = result, [], []
        elif op == "OpFunctionParameter":
            parameters[function].append(result)
        elif op == "OpReturnValue":
            returns[function].append(ids[0])
        elif op == "OpFunctionCall":
            calls.append(ids[1:])
        elif op == "OpStore":
            stores.setdefault(ids[0], []).append(ids[1])
        elif op in ("OpBranchConditional", "OpSwitch"):
            roots.append(ids[0])
        elif op == "OpSelect":
            roots.append(ids[1])
        elif op in ("OpConvertFToS", "OpConvertFToU"):
            roots.append(ids[1])
        elif op == "OpExtInst" and rest.split()[2] in JUMPS:
            roots += ids[2:]
        elif IMAGE.match(op):
            roots.append(ids[1] if op == "OpImageWrite" else ids[2])
        if op in ("OpAccessChain", "OpInBoundsAccessChain"):
            roots += ids[2:]

    def variable(pointer):
        while defined.get(pointer, ("",))[0] in ("OpAccessChain", "OpInBoundsAccessChain"):
            pointer = defined[pointer][1][0]
        return pointer

    written = {}
    for pointer, values in stores.items():
        written.setdefault(variable(pointer), []).extend(values)
    # By value or through a pointer, an argument flows into the parameter and back.
    for callee, *arguments in calls:
        for parameter, argument in zip(parameters.get(callee, []), arguments):
            written.setdefault(parameter, []).append(argument)
            written.setdefault(variable(argument), []).append(parameter)

    seen, pending = set(), list(roots)
    while pending:
        current = pending.pop()
        if current in seen:
            continue
        seen.add(current)
        op, operands = defined.get(current, ("", []))
        pending += operands
        pending += written.get(current, [])
        if op == "OpFunctionCall":
            pending += returns.get(operands[0], [])
    return len(relaxed), sorted(relaxed & seen)


def check(file):
    try:
        return inspect(disassemble(file.read_text()))
    except ValueError as error:
        return error


def main():
    if len(sys.argv) != 2 or not (dump := Path(sys.argv[1])).joinpath("high").is_dir():
        sys.exit(__doc__)
    modes = sorted(d.name for d in dump.iterdir() if d.is_dir() and d.name != "high")
    files = sorted(f.name for f in (dump / "high").glob("*.comp"))
    failed = 0
    with ThreadPoolExecutor() as pool:
        results = {mode: list(pool.map(check, [dump / mode / f for f in files])) for mode in ["high", *modes]}
    compiled = sum(not isinstance(r, ValueError) for r in results["high"])
    for mode in modes:
        lowered = 0
        for file, before, after in zip(files, results["high"], results[mode]):
            if isinstance(after, ValueError):
                if not isinstance(before, ValueError):
                    failed += 1
                    print(f"FAIL {mode}/{file}: no longer compiles: {after}")
                continue
            lowered += after[0] > before[0]
            if len(after[1]) > len(before[1]):
                failed += 1
                print(f"FAIL {mode}/{file}: relaxed values reach a position or a condition: {' '.join(after[1][:8])}")
        print(f"{mode}: {lowered} of {compiled} shaders compute more in reduced precision")
        # A run that lowered nothing proves nothing.
        failed += lowered == 0
    if compiled < len(files):
        print(f"{len(files) - compiled} shaders do not compile here in any mode")
    sys.exit(1 if failed or not modes else 0)


if __name__ == "__main__":
    main()
