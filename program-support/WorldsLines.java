import mars.Globals;
import mars.MIPSprogram;
import mars.ProgramStatement;
import mars.assembler.Symbol;
import mars.mips.hardware.AccessNotice;
import mars.mips.hardware.AddressErrorException;
import mars.mips.hardware.Memory;
import mars.mips.hardware.MemoryAccessNotice;
import mars.mips.hardware.RegisterFile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Observable;
import java.util.Observer;

// Sends @line_started for each line of the student's file as it starts, and
// @variable_changed for each register and data label that the line changed.
class WorldsLines implements WorldsRun.Step {
    // The registers the student sees. The others change on most calls ($ra,
    // $sp, $fp), or belong to the assembler ($at), the kernel ($k0, $k1) or the
    // data segment ($gp).
    static final List<String> SHOWN_REGISTERS = Arrays.asList(
        "$v0", "$v1", "$a0", "$a1", "$a2", "$a3",
        "$t0", "$t1", "$t2", "$t3", "$t4", "$t5", "$t6", "$t7", "$t8", "$t9",
        "$s0", "$s1", "$s2", "$s3", "$s4", "$s5", "$s6", "$s7",
        "hi", "lo");

    static final int LINE_LIMIT = 10000;

    private static int[] shown;
    private static int[] values;
    private static boolean tracing = true;
    private static int linesStarted = 0;
    private static int lastLine = -1;
    private static int lastAddress = -1;
    private static boolean lastInStudentFile = false;
    private static boolean runningStudentInstruction = false;
    private static final Map<String, Integer> changedLabels = new LinkedHashMap<>();
    private static Symbol[] studentLabels;
    private static int[] labelEnds;

    WorldsLines() {
        shown = new int[SHOWN_REGISTERS.size()];
        for (int i = 0; i < shown.length; i++) shown[i] = registerNumber(SHOWN_REGISTERS.get(i));
        values = new int[shown.length];
    }

    // RegisterFile numbers hi and lo 33 and 34, after the program counter.
    private static int registerNumber(String name) {
        if (name.equals("hi")) return 33;
        if (name.equals("lo")) return 34;
        return RegisterFile.getNumber(name);
    }

    public void fetched(ProgramStatement statement, int address, boolean inStudentFile) {
        runningStudentInstruction = inStudentFile;
        if (!tracing) return;
        if (!inStudentFile) {
            if (lastInStudentFile) sendChanges();
            lastInStudentFile = false;
            return;
        }
        // Whatever ran outside the student's file, such as a world call, changed
        // registers as it liked. A world function's result is already in its call's event.
        if (!lastInStudentFile) takeSnapshot();
        lastInStudentFile = true;

        int line = statement.getSourceLine();
        // A pseudo-instruction such as `blt` or `la` is several instructions with one line.
        if (line != lastLine || address <= lastAddress) {
            sendChanges();
            if (linesStarted == LINE_LIMIT) {
                WorldsRun.send("@lines_stopped", "" + line);
                tracing = false;
                return;
            }
            linesStarted++;
            WorldsRun.send("@line_started", "" + line);
            lastLine = line;
        }
        lastAddress = address;
    }

    static void finish() {
        if (tracing && lastInStudentFile) sendChanges();
    }

    private static void takeSnapshot() {
        for (int i = 0; i < shown.length; i++) values[i] = RegisterFile.getValue(shown[i]);
        changedLabels.clear();
    }

    private static void sendChanges() {
        if (lastLine < 0) {
            takeSnapshot();
            return;
        }
        String line = "" + lastLine;
        for (int i = 0; i < shown.length; i++) {
            int value = RegisterFile.getValue(shown[i]);
            if (value == values[i]) continue;
            values[i] = value;
            WorldsRun.send("@variable_changed", line, SHOWN_REGISTERS.get(i), "" + value);
        }
        for (Map.Entry<String, Integer> label : changedLabels.entrySet()) {
            WorldsRun.send("@variable_changed", line, label.getKey(), "" + label.getValue());
        }
        changedLabels.clear();
    }

    // A data label is named from the student's own symbols, as `counter`, or
    // `array+8` for a write 8 bytes past the label. A label covers the bytes up
    // to the next label in any file.
    static void watchData() throws AddressErrorException {
        List<Symbol> student = new ArrayList<>();
        List<Integer> all = new ArrayList<>();
        for (MIPSprogram program : WorldsRun.programs) {
            for (Object symbol : program.getLocalSymbolTable().getDataSymbols()) {
                all.add(((Symbol) symbol).getAddress());
                if (program == WorldsRun.programs.get(0)) student.add((Symbol) symbol);
            }
        }
        for (Object symbol : Globals.symbolTable.getDataSymbols()) all.add(((Symbol) symbol).getAddress());
        student.sort((a, b) -> Integer.compare(a.getAddress(), b.getAddress()));
        studentLabels = student.toArray(new Symbol[0]);
        labelEnds = new int[studentLabels.length];
        for (int i = 0; i < studentLabels.length; i++) {
            int end = Memory.heapBaseAddress;
            for (int address : all) if (address > studentLabels[i].getAddress() && address < end) end = address;
            labelEnds[i] = end;
        }
        if (studentLabels.length == 0) return;
        Globals.memory.addObserver(new DataObserver(), Memory.dataBaseAddress, Memory.heapBaseAddress - Memory.WORD_LENGTH_BYTES);
    }

    static class DataObserver implements Observer {
        public void update(Observable observable, Object object) {
            MemoryAccessNotice notice = (MemoryAccessNotice) object;
            if (!tracing || !runningStudentInstruction) return;
            if (!notice.accessIsFromMIPS() || notice.getAccessType() != AccessNotice.WRITE) return;
            int address = notice.getAddress();
            for (int i = studentLabels.length - 1; i >= 0; i--) {
                int start = studentLabels[i].getAddress();
                if (address < start) continue;
                if (address >= labelEnds[i]) return;
                String name = address == start ? studentLabels[i].getName() : studentLabels[i].getName() + "+" + (address - start);
                // A byte or half-word store sends the bytes it stored, such as 72 for "H".
                int value = notice.getValue();
                if (notice.getLength() == 1) value &= 0xff;
                if (notice.getLength() == 2) value &= 0xffff;
                changedLabels.put(name, value);
                return;
            }
        }
    }
}
