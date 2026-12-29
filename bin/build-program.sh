#!/usr/bin/env bash

# Synopsis:
# Check once that the program in a folder assembles, and write the line of each
# of its instructions to lines.mips, so bin/run-program.sh can run it any number of times.

# Arguments:
# $1: path to the folder that holds the program's .mips files

# Output:
# The assembler's messages on error output, and its exit code.
# lines.mips is left in the folder.

# Example:
# ./bin/build-program.sh path/to/program/folder/

if [ -z "$1" ]; then
    echo "usage: ./bin/build-program.sh path/to/program/folder/" >&2
    exit 1
fi

if [ -n "${INTEROP_CALLS:-}" ]; then
    printf '@launched\tprograms.stdout\tprograms.executed_lines\tprograms.structured_errors\tprograms.stdout_per_line\n' > "${INTEROP_CALLS}"
fi

cd "$1" || exit 1

# The program can name text_lines, so the label has to exist before the lines are known.
printf '.data\n.globl text_lines\ntext_lines: .word 0\n' > lines.mips

# main.mips comes first, so its instructions start at the first address of the text segment.
files=(main.mips)
for file in *.mips; do
    [ "${file}" != main.mips ] && files+=("${file}")
done

# After an error MARS also says that it has nothing to dump, which is left out.
# So is what Java logs when it first creates its preferences directory, as in bin/run.sh.
java -XX:AOTCache=/opt/test-runner/mars.aot -Djava.util.prefs.userRoot=/tmp -jar /opt/test-runner/Mars4_5.jar \
    nc me a ae1 dump .text SegmentWindow "${PWD}/text-segment.txt" "${files[@]}" 2> assembler-messages.txt
exit_code=$?
grep -v -e "nothing to dump" -e '^INFO' -e 'java\.util\.prefs\.FileSystemPreferences' assembler-messages.txt >&2
rm assembler-messages.txt
if [ ${exit_code} -ne 0 ]; then
    # WorldsRun assembles the files again, and sends each error as an @error_raised event.
    if [ -n "${INTEROP_CALLS:-}" ]; then
        java -XX:AOTCache=/opt/test-runner/mars.aot -Djava.util.prefs.userRoot=/tmp -cp /opt/test-runner/Mars4_5.jar \
            WorldsRun --assemble "${INTEROP_CALLS}" "${files[@]}" > /dev/null 2>&1
    fi
    exit ${exit_code}
fi

# Each row of the dump is an instruction: its address, its code, 22 columns of
# basic assembly, then the source line's number. A second row made from the same
# source line has no number.
awk '
    /^0x/ {
        source = substr($0, 47)
        if (source ~ /^[0-9]/) line = source + 0
        lines[count++] = line
    }
    END {
        print ".data"
        print ".globl text_lines"
        print "text_lines: .word " count
        for (i = 0; i < count; i++) print "        .word " lines[i]
    }
' text-segment.txt > lines.mips
rm text-segment.txt
