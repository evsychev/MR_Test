package org.example.vision;

import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static java.lang.foreign.ValueLayout.*;

/** Confined, checked calls to the librealsense2 C ABI. */
final class RealSenseLibrary {
    private final SymbolLookup symbols;
    private final Map<String, MethodHandle> calls = new HashMap<>();
    private final MemorySegment error;
    private final Linker linker = Linker.nativeLinker();

    RealSenseLibrary(Path path, Arena lifetime) {
        symbols = SymbolLookup.libraryLookup(path.toAbsolutePath(), lifetime);
        error = lifetime.allocate(ADDRESS);
    }

    Object checked(String function, MemoryLayout result, Object... args) {
        Object[] checkedArgs = Arrays.copyOf(args, args.length + 1);
        error.set(ADDRESS, 0, MemorySegment.NULL);
        checkedArgs[args.length] = error;
        Object value = invoke(function, result, checkedArgs);
        MemorySegment failure = error.get(ADDRESS, 0);
        if (!failure.equals(MemorySegment.NULL)) {
            try {
                MemorySegment message = (MemorySegment) invoke("rs2_get_error_message", ADDRESS, failure);
                throw new IllegalStateException(function + ": " + message.reinterpret(4096).getString(0));
            } finally {
                invoke("rs2_free_error", null, failure);
            }
        }
        return value;
    }

    MemorySegment resource(Arena lifetime, String cleanup, String function, Object... args) {
        MemorySegment handle = (MemorySegment) checked(function, ADDRESS, args);
        if (handle.equals(MemorySegment.NULL)) throw new IllegalStateException(function + " returned null");
        return handle.reinterpret(0, lifetime, address -> invoke(cleanup, null, address));
    }

    Object invoke(String function, MemoryLayout result, Object... args) {
        MethodHandle handle = calls.computeIfAbsent(function, name -> {
            MemoryLayout[] parameters = new MemoryLayout[args.length];
            for (int i = 0; i < args.length; i++) {
                parameters[i] = switch (args[i]) {
                    case MemorySegment ignored -> ADDRESS;
                    case Integer ignored -> JAVA_INT;
                    default -> throw new IllegalArgumentException("Unsupported C argument");
                };
            }
            FunctionDescriptor signature = result == null
                    ? FunctionDescriptor.ofVoid(parameters) : FunctionDescriptor.of(result, parameters);
            return linker.downcallHandle(symbols.findOrThrow(name), signature);
        });
        try {
            return handle.invokeWithArguments(args);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException(function, failure);
        }
    }
}
