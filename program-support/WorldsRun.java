import mars.ErrorList;
import mars.Globals;
import mars.MIPSprogram;
import mars.ProcessingException;
import mars.ProgramStatement;
import mars.Settings;
import mars.mips.hardware.AccessNotice;
import mars.mips.hardware.AddressErrorException;
import mars.mips.hardware.Memory;
import mars.mips.hardware.MemoryAccessNotice;
import mars.mips.hardware.MemoryConfigurations;
import mars.mips.hardware.RegisterFile;
import mars.util.FilenameFinder;
import mars.simulator.ProgramArgumentList;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Observable;
import java.util.Observer;

// Runs a program in MARS as `java -jar Mars4_5.jar nc me sm ae1 se1 <files> pa <args>` does,
// and sends Worlds events about it down the calls pipe.
//
// Usage: java -cp Mars4_5.jar WorldsRun <calls pipe> main.mips other.mips ... pa <program arguments>
// The first file is the student's. If the calls pipe is "-", no events are sent.
// With --assemble first, it only assembles the files, and sends any errors.
public class WorldsRun {
    // Each of these is told about every instruction MARS fetches, in this order.
    interface Step {
        void fetched(ProgramStatement statement, int address, boolean inStudentFile);
    }

    static final List<Step> steps = new ArrayList<>();
    static String studentFile;
    static MIPSprogram code;
    static ArrayList<MIPSprogram> programs;
    static boolean assembleOnly = false;

    private static PrintStream events;

    static String escape(String text) {
        return text.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
    }

    static void send(String... fields) {
        if (events != null) events.print(String.join("\t", fields) + "\n");
    }

    static boolean sending() {
        return events != null;
    }

    // The interop layer writes each world call with a syscall, so events sent
    // before it are flushed first, and reach the caller in order.
    static void flushEvents() {
        if (events != null) events.flush();
    }

    static boolean inStudentFile(ProgramStatement statement) {
        return statement.getSourceMIPSprogram() != null && statement.getSourceMIPSprogram().getFilename().equals(studentFile);
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        Globals.initialize(false);
        MemoryConfigurations.setCurrentConfiguration(MemoryConfigurations.getDefaultConfiguration());
        Globals.getSettings().setBooleanSettingNonPersistent(Settings.DELAYED_BRANCHING_ENABLED, false);
        Globals.getSettings().setBooleanSettingNonPersistent(Settings.SELF_MODIFYING_CODE_ENABLED, false);

        if (args[0].equals("--assemble")) {
            assembleOnly = true;
            args = Arrays.copyOfRange(args, 1, args.length);
        }
        if (!args[0].equals("-")) {
            OutputStream pipe = new FileOutputStream(args[0], true);
            events = new PrintStream(new BufferedOutputStream(pipe, 1 << 16), false);
            Runtime.getRuntime().addShutdownHook(new Thread(WorldsRun::flushEvents));
        }
        ArrayList<String> files = new ArrayList<>();
        ArrayList<String> programArguments = new ArrayList<>();
        int i = 1;
        for (; i < args.length && !args[i].equals("pa"); i++) files.add(args[i]);
        for (i++; i < args.length; i++) programArguments.add(args[i]);

        System.exit(run(files, programArguments));
    }

    // Returns the exit code, as MARS does with `ae1 se1`.
    static int run(ArrayList<String> files, ArrayList<String> programArguments) {
        PrintStream messages = System.err;
        code = new MIPSprogram();
        boolean ran = false;
        try {
            studentFile = new File(files.get(0)).getAbsolutePath();
            @SuppressWarnings("unchecked")
            ArrayList<String> found = FilenameFinder.getFilenameList(files, FilenameFinder.MATCH_ALL_EXTENSIONS);
            @SuppressWarnings("unchecked")
            ArrayList<MIPSprogram> prepared = code.prepareFilesForAssembly(found, studentFile, null);
            programs = prepared;
            ErrorList warnings = code.assemble(programs, true, false);
            if (warnings != null && warnings.warningsOccurred()) messages.println(warnings.generateWarningReport());
            if (assembleOnly) return 0;
            RegisterFile.initializeProgramCounter(true);
            new ProgramArgumentList(programArguments).storeProgramArguments();

            steps.add(new WorldsStdout());
            steps.add(new WorldsLines());
            steps.add(new WorldsErrors());
            Globals.memory.addObserver(new FetchObserver(), Memory.textBaseAddress, Memory.textLimitAddress);
            WorldsLines.watchData();

            WorldsStdout.install();
            ran = true;
            code.simulate(-1);
            WorldsStdout.send();
            WorldsLines.finish();
        } catch (ProcessingException e) {
            if (ran) {
                WorldsStdout.send();
                WorldsLines.finish();
                WorldsErrors.ranIntoError(e);
            } else {
                WorldsErrors.didNotAssemble(e);
            }
            Globals.exitCode = 1;
            messages.println(e.errors().generateErrorAndWarningReport());
            messages.println("Processing terminated due to errors.");
        } catch (AddressErrorException e) {
            Globals.exitCode = 1;
            messages.println(e.getMessage());
        }
        flushEvents();
        return Globals.exitCode;
    }

    // MARS reads each instruction from memory before it runs it, and tells
    // observers of the text segment about that read.
    static class FetchObserver implements Observer {
        public void update(Observable observable, Object object) {
            MemoryAccessNotice notice = (MemoryAccessNotice) object;
            if (!notice.accessIsFromMIPS() || notice.getAccessType() != AccessNotice.READ) return;
            int address = notice.getAddress();
            ProgramStatement statement;
            try {
                statement = Globals.memory.getStatementNoNotify(address);
            } catch (AddressErrorException e) {
                return;
            }
            if (statement == null) return;
            boolean student = inStudentFile(statement);
            for (Step step : steps) step.fetched(statement, address, student);
            if (statement.getInstruction() != null && statement.getInstruction().getName().equals("syscall")) flushEvents();
        }
    }
}
