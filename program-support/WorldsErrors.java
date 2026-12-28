import mars.ErrorMessage;
import mars.Globals;
import mars.ProcessingException;
import mars.ProgramStatement;
import mars.assembler.Symbol;
import mars.assembler.SymbolTable;
import mars.mips.hardware.AddressErrorException;
import mars.mips.hardware.Coprocessor0;
import mars.mips.hardware.RegisterFile;

import java.io.File;
import java.util.ArrayDeque;
import java.util.Deque;

// Sends @error_raised for each assembler error, and for a runtime error with
// @error_frame_added for each of the student's functions that was running.
class WorldsErrors implements WorldsRun.Step {
    private static class Frame {
        final String function;
        final int callLine;
        final int returnAddress;

        Frame(String function, int callLine, int returnAddress) {
            this.function = function;
            this.callLine = callLine;
            this.returnAddress = returnAddress;
        }
    }

    // MARS puts the cause of a runtime exception in Coprocessor 0's cause register.
    // The names follow MARS's own names for each cause.
    private static String type(int cause) {
        switch (cause) {
            case 4: return "AddressErrorLoad";
            case 5: return "AddressErrorStore";
            case 8: return "Syscall";
            case 9: return "Breakpoint";
            case 10: return "ReservedInstruction";
            case 12: return "ArithmeticOverflow";
            case 13: return "Trap";
            case 15: return "DivideByZero";
            case 16: return "FloatingPointOverflow";
            case 17: return "FloatingPointUnderflow";
            default: return "";
        }
    }

    private static final Deque<Frame> frames = new ArrayDeque<>();
    private static int lastLine = 0;
    private static int callLine = -1;
    private static int returnAddress;

    // A jal or jalr from the student's file that lands in the student's file
    // starts a frame, and the frame ends when the code reaches the address after the jal.
    public void fetched(ProgramStatement statement, int address, boolean inStudentFile) {
        if (!inStudentFile) {
            callLine = -1;
            return;
        }
        while (!frames.isEmpty() && frames.peek().returnAddress == address) frames.pop();
        if (callLine >= 0) frames.push(new Frame(functionAt(address), callLine, returnAddress));
        callLine = -1;

        lastLine = statement.getSourceLine();
        String name = statement.getInstruction() == null ? "" : statement.getInstruction().getName();
        if (name.equals("jal") || name.equals("jalr")) {
            callLine = lastLine;
            returnAddress = address + 4;
        }
    }

    private static String functionAt(int address) {
        SymbolTable symbols = WorldsRun.programs.get(0).getLocalSymbolTable();
        Symbol symbol = symbols.getSymbolGivenAddressLocalOrGlobal("" + address);
        return symbol == null ? "" : symbol.getName();
    }

    private static boolean dividing() {
        try {
            ProgramStatement statement = Globals.memory.getStatementNoNotify(RegisterFile.getProgramCounter() - 4);
            if (statement == null || statement.getSourceMIPSprogram() == null) return false;
            String source = (String) statement.getSourceMIPSprogram().getSourceList().get(statement.getSourceLine() - 1);
            return source.replaceFirst("^\\s*[\\w.$]+:", "").trim().matches("(?i)(div|divu|rem|remu)\\s.*");
        } catch (AddressErrorException e) {
            return false;
        }
    }

    private static String kind(ErrorMessage error) {
        String message = error.getMessage();
        if (message.contains("not found in symbol table") || message.contains("already defined")) return "compile";
        return "syntax";
    }

    static void didNotAssemble(ProcessingException exception) {
        for (Object item : exception.errors().getErrorMessages()) {
            ErrorMessage error = (ErrorMessage) item;
            if (error.isWarning()) continue;
            String file = new File(error.getFilename()).getName();
            String raw = "Error in " + file + " line " + error.getLine() + " column " + error.getPosition() + ": " + error.getMessage();
            WorldsRun.send("@error_raised", kind(error), "" + error.getLine(), "", WorldsRun.escape(error.getMessage()),
                "file", file, "start_column", "" + error.getPosition(), "raw", WorldsRun.escape(raw));
        }
    }

    // An error in another file, such as a world's library, is sent with the
    // line of the student's last instruction, which is the call that led to it.
    static void ranIntoError(ProcessingException exception) {
        ErrorMessage error = (ErrorMessage) exception.errors().getErrorMessages().get(0);
        String message = error.getMessage().replaceFirst("^Runtime exception at 0x[0-9a-f]+: ", "").trim();
        boolean inStudentFile = new File(error.getFilename()).getAbsolutePath().equals(WorldsRun.studentFile);
        int line = inStudentFile ? error.getLine() : lastLine;
        int cause = (Coprocessor0.getValue(Coprocessor0.CAUSE) >> 2) & 0x1f;
        String type = type(cause);
        // MARS's div and rem pseudo-instructions check for a zero divisor with a break.
        if (cause == 9 && dividing()) {
            type = "DivideByZero";
            message = "division by zero";
        }
        String raw = error.getFilename().isEmpty()
            ? error.getMessage()
            : "Error in " + new File(error.getFilename()).getName() + " line " + error.getLine() + ": " + error.getMessage();
        WorldsRun.send("@error_raised", "runtime", "" + line, type, WorldsRun.escape(message),
            "file", "main.mips", "raw", WorldsRun.escape(raw));

        Frame[] running = frames.toArray(new Frame[0]);
        int frameLine = line;
        for (Frame frame : running) {
            WorldsRun.send("@error_frame_added", "" + frameLine, "main.mips", frame.function);
            frameLine = frame.callLine;
        }
        WorldsRun.send("@error_frame_added", "" + frameLine, "main.mips", "solution");
    }
}
