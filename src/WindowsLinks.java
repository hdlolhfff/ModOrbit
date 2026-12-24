import java.lang.foreign.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import static java.lang.foreign.ValueLayout.*;

/** Windows has no unix:nlink attribute. Query file metadata without write access. */
final class WindowsLinks {
    static boolean single(Path file) {
        try (Arena arena = Arena.ofConfined()) {
            var kernel = SymbolLookup.libraryLookup(Path.of(System.getenv("SystemRoot"), "System32", "kernel32.dll"), arena);
            var linker = Linker.nativeLinker();
            var open = linker.downcallHandle(kernel.findOrThrow("CreateFileW"),
                FunctionDescriptor.of(ADDRESS,ADDRESS,JAVA_INT,JAVA_INT,ADDRESS,JAVA_INT,JAVA_INT,ADDRESS));
            var info = linker.downcallHandle(kernel.findOrThrow("GetFileInformationByHandle"),
                FunctionDescriptor.of(JAVA_INT,ADDRESS,ADDRESS));
            var close = linker.downcallHandle(kernel.findOrThrow("CloseHandle"),
                FunctionDescriptor.of(JAVA_INT,ADDRESS));
            var name = arena.allocateFrom(file.toString(),StandardCharsets.UTF_16LE);
            // Zero desired access, share read/write/delete, OPEN_EXISTING, OPEN_REPARSE_POINT.
            var handle = (MemorySegment)open.invoke(name,0,7,MemorySegment.NULL,3,0x00200000,MemorySegment.NULL);
            if (handle.address()==-1L || handle.address()==0L) return false;
            try {
                // BY_HANDLE_FILE_INFORMATION: DWORD attributes at 0, nNumberOfLinks at 40.
                var details = arena.allocate(52,4);
                return (int)info.invoke(handle,details)!=0 && (details.get(JAVA_INT,0)&0x410)==0 &&
                    details.get(JAVA_INT,40)==1;
            } finally { close.invoke(handle); }
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError fatal) throw fatal;
            return false;
        }
    }
}
