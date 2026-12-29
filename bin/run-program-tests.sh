#!/usr/bin/env bash

# Synopsis:
# Test bin/build-program.sh and bin/run-program.sh by building the programs in
# program-tests/ and running them with a stand-in for the caller on the other
# end of the two named pipes.

# Output:
# Outputs what differs from the expected calls, output and exit codes.

# Example:
# ./bin/run-program-tests.sh

exit_code=0
work_dir=$(mktemp -d)

# Copies a program's folder to a place the build can write to, and builds it.
# $1: program folder
build_program() {
    if [ -d "${work_dir}/program" ]; then rm -r "${work_dir}/program"; fi
    cp -r "$1" "${work_dir}/program"
    bin/build-program.sh "${work_dir}/program" > "${work_dir}/build-output" 2>&1
    build_exit_code=$?
}

# Runs the program, records each line it sends, and answers each one with the given reply.
# $1: reply to each call
run_program() {
    if [ -p "${work_dir}/calls" ]; then rm "${work_dir}/calls" "${work_dir}/replies"; fi
    mkfifo "${work_dir}/calls" "${work_dir}/replies"
    : > "${work_dir}/received"

    INTEROP_CALLS="${work_dir}/calls" INTEROP_REPLIES="${work_dir}/replies" \
        bin/run-program.sh "${work_dir}/program" > "${work_dir}/output" 2> "${work_dir}/error-output" &
    program=$!

    # A program that never opens the pipes would leave these opens waiting, so they run in the background.
    (
        exec 3< "${work_dir}/calls" 4> "${work_dir}/replies"
        while IFS= read -r call <&3; do
            printf '%s\n' "${call}" >> "${work_dir}/received"
            case "${call}" in @*) continue ;; esac
            case "${call}" in
                program_started*) printf 'ok\n' >&4 ;;
                *) printf '%b\n' "$1" >&4 ;;
            esac
        done
    ) &
    caller=$!

    wait "${program}"
    program_exit_code=$?
    # The caller may still be reading what the program sent. Opening a pipe to read and write doesn't wait,
    # and lets the caller's own opens finish if the program never opened the pipes.
    # The caller then reads to the end of the calls, and is stopped if it takes too long.
    exec 5<> "${work_dir}/calls" 6<> "${work_dir}/replies"
    exec 5>&- 6>&-
    (sleep 10; kill "${caller}" 2> /dev/null) &
    timer=$!
    wait "${caller}" 2> /dev/null
    kill "${timer}" 2> /dev/null
}

check() {
    if [ "$2" != "$3" ]; then
        echo "$1: expected '$3', got '$2'"
        exit_code=1
    fi
}

echo "maze: one build, then three runs of it"
build_program program-tests/maze
check "maze: build exit code" "${build_exit_code}" 0
check "maze: build output" "$(cat "${work_dir}/build-output")" ""

echo "maze: comparing the calls to expected_calls.txt"
run_program 'ok\ttrue'
diff "${work_dir}/received" program-tests/maze/expected_calls.txt || exit_code=1
check "maze: exit code" "${program_exit_code}" 0
check "maze: output" "$(cat "${work_dir}/output")" ""
check "maze: error output" "$(wc -c < "${work_dir}/error-output" | tr -d ' ')" 0

echo "maze: a failed call stops the program"
run_program 'error\tYou walked into a wall'
check "maze, failed call: calls" "$(tr '\n\t' ', ' < "${work_dir}/received")" "@launched programs.stdout programs.executed_lines programs.structured_errors programs.stdout_per_line,program_started 0,@line_started 8,@line_started 9,@line_started 11,move 11,"
check "maze, failed call: exit code" "${program_exit_code}" 1

echo "maze: a done reply ends the program"
run_program 'done'
check "maze, done: calls" "$(tr '\n\t' ', ' < "${work_dir}/received")" "@launched programs.stdout programs.executed_lines programs.structured_errors programs.stdout_per_line,program_started 0,@line_started 8,@line_started 9,@line_started 11,move 11,"
check "maze, done: exit code" "${program_exit_code}" 0

echo "lines: a loop, a call to the student's own function, a data label and world calls"
build_program program-tests/lines
check "lines: build exit code" "${build_exit_code}" 0
run_program 'ok\ttrue'
diff "${work_dir}/received" program-tests/lines/expected_calls.txt || exit_code=1
check "lines: exit code" "${program_exit_code}" 0
check "lines: output" "$(cat "${work_dir}/output")" ""

echo "long-loop: the lines stop after 10,000, and the program carries on and prints"
build_program program-tests/long-loop
run_program 'ok'
check "long-loop: lines started" "$(grep -c '^@line_started' "${work_dir}/received")" 10000
check "long-loop: last events" "$(tail -n 2 "${work_dir}/received" | tr '\n\t' ', ')" "@lines_stopped 7,@stdout_written 10 6000,"
check "long-loop: exit code" "${program_exit_code}" 0

echo "runtime-error: the error comes with the student's functions that were running"
build_program program-tests/runtime-error
run_program 'ok'
diff "${work_dir}/received" program-tests/runtime-error/expected_calls.txt || exit_code=1
check "runtime-error: exit code" "${program_exit_code}" 1
grep -q "main.mips line 20: Runtime exception" "${work_dir}/error-output" || {
    echo "runtime-error: the error output has no error for line 20"
    exit_code=1
}

echo "does-not-assemble: the assembler's error and exit code come back from the build"
build_program program-tests/does-not-assemble
check "does-not-assemble: build exit code" "${build_exit_code}" 1
grep -q "main.mips line 5 column 9" "${work_dir}/build-output" || {
    echo "does-not-assemble: the build's output has no error for line 5"
    cat "${work_dir}/build-output"
    exit_code=1
}

echo "does-not-assemble: the build sends the error as an event"
INTEROP_CALLS="${work_dir}/build-events" bin/build-program.sh "${work_dir}/program" > /dev/null 2>&1
check "does-not-assemble: events" "$(cat "${work_dir}/build-events")" "$(printf '%s\t' @launched programs.stdout programs.executed_lines programs.structured_errors programs.stdout_per_line | sed 's/\t$//')
$(printf '%s\t' @error_raised syntax 5 '' '"hop" is not a recognized operator' file main.mips start_column 9 raw 'Error in main.mips line 5 column 9: "hop" is not a recognized operator' | sed 's/\t$//')"

echo "not-built: a program that wasn't built doesn't run"
rm "${work_dir}/program/lines.mips"
run_program 'ok'
check "not-built: exit code" "${program_exit_code}" 1
grep -q "Run bin/build-program.sh first" "${work_dir}/error-output" || {
    echo "not-built: the error output doesn't say that the program wasn't built"
    exit_code=1
}

rm -r "${work_dir}"
exit ${exit_code}
