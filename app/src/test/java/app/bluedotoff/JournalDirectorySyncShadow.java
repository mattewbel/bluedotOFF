package app.bluedotoff;

import android.system.ErrnoException;
import android.system.Os;
import java.io.File;
import java.io.FileDescriptor;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.Resetter;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/** JVM-only directory descriptors. File contents use real fsync; this does not simulate power-loss durability.
 * JournalFiles fault-injection tests cover failed directory sync separately; Android always uses the real Os APIs.
 */
@Implements(Os.class)
public class JournalDirectorySyncShadow {
    private static final Set<FileDescriptor> directories = Collections.newSetFromMap(new IdentityHashMap<>());
    @Resetter public static synchronized void reset() { directories.clear(); }
    @Implementation protected static synchronized FileDescriptor open(String path, int flags, int mode) throws ErrnoException {
        if (new File(path).isDirectory()) {
            FileDescriptor descriptor = new FileDescriptor(); directories.add(descriptor); return descriptor;
        }
        return Shadow.directlyOn(Os.class, "open", ClassParameter.from(String.class, path),
            ClassParameter.from(int.class, flags), ClassParameter.from(int.class, mode));
    }
    @Implementation protected static synchronized void fsync(FileDescriptor descriptor) throws ErrnoException {
        if (!directories.contains(descriptor)) Shadow.directlyOn(Os.class, "fsync", ClassParameter.from(FileDescriptor.class, descriptor));
    }
    @Implementation protected static synchronized void close(FileDescriptor descriptor) throws ErrnoException {
        if (!directories.remove(descriptor)) Shadow.directlyOn(Os.class, "close", ClassParameter.from(FileDescriptor.class, descriptor));
    }
}
