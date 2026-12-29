#!/usr/bin/env bash

# Synopsis:
# Run the program in a folder once, after bin/build-program.sh has checked it.

# Arguments:
# $1: path to the folder that holds the program's .mips files

# Environment:
# INTEROP_CALLS and INTEROP_REPLIES are the paths of two named pipes, set by the caller.
# A MIPS program can't read the environment, so they are passed as the program's two arguments.

# Output:
# The program's output and exit code. MARS's own messages go to error output when the program ends.

# Example:
# INTEROP_CALLS=/tmp/calls INTEROP_REPLIES=/tmp/replies ./bin/run-program.sh path/to/program/folder/

if [ -z "$1" ]; then
    echo "usage: ./bin/run-program.sh path/to/program/folder/" >&2
    exit 1
fi

# The program inherits this open end of the calls pipe, so a caller that reads
# the pipe until it closes also reads the program's calls.
if [ -n "${INTEROP_CALLS:-}" ]; then
    exec 9> "${INTEROP_CALLS}"
    printf '@launched\tprograms.stdout\tprograms.executed_lines\tprograms.structured_errors\tprograms.stdout_per_line\n' >&9
fi

cd "$1" || exit 1

if [ ! -f lines.mips ]; then
    echo "$1 has no lines.mips. Run bin/build-program.sh first." >&2
    exit 1
fi

# The files go in the same order as in the build, so every instruction keeps its address.
files=(main.mips)
for file in *.mips; do
    [ "${file}" != main.mips ] && files+=("${file}")
done

# WorldsRun runs the program as `java -jar Mars4_5.jar nc me sm ae1 se1` does, and
# sends the events of the run down the calls pipe. Its source is in program-support/.
messages=$(mktemp)
java -XX:AOTCache=/opt/test-runner/mars.aot -Djava.util.prefs.userRoot=/tmp -cp /opt/test-runner/Mars4_5.jar \
    WorldsRun "${INTEROP_CALLS:--}" "${files[@]}" pa "${INTEROP_CALLS}" "${INTEROP_REPLIES}" 2> "${messages}"
exit_code=$?

# MARS ends every run with an empty line among its messages, which is left out,
# so a run with no error has no error output.
sed '${/^$/d}' "${messages}" >&2
rm "${messages}"
exit ${exit_code}
