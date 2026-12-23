package app.bluedotoff

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import app.bluedotoff.adb.ShizukuStartService
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class Boundary138Test {
    private val c: Context get()=RuntimeEnvironment.getApplication()

    @Test fun starterChecksInstalledPackageUidWithBothServiceConstructors() {
        val expected=c.packageManager.getPackageUid(BuildConfig.APPLICATION_ID,0)
        for(service in listOf(ShizukuStartService(c),ShizukuStartService())) {
            assertTrue(service.ownCaller(expected))
            assertFalse(service.ownCaller(expected+1))
            assertFalse(service.ownCaller(expected+100000))
            assertFalse(service.ownCaller(-1))
        }
    }

    @Test fun replacingALongerFileExplicitlyTruncatesIt() {
        val file=File(c.cacheDir,"list-overwrite")
        val uri=Uri.parse("content://test.lists/items")
        var requested=""
        val provider=object: ContentProvider() {
            override fun onCreate()=true
            override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor {
                requested=mode
                return ParcelFileDescriptor.open(file,ParcelFileDescriptor.parseMode(mode))
            }
            override fun getType(uri:Uri)="application/octet-stream"
            override fun insert(uri:Uri,values:ContentValues?):Uri?=null
            override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor?=null
            override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?)=0
            override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?)=0
        }
        provider.attachInfo(c,ProviderInfo().apply { authority=uri.authority })
        ShadowContentResolver.registerProviderInternal(requireNotNull(uri.authority),provider)
        val replacement=byteArrayOf(1,2,3)
        file.writeBytes(ByteArray(320){42})
        ChoiceTransfer.write(c,uri,replacement)
        assertEquals("wt",requested)
        assertArrayEquals(replacement,file.readBytes())
    }
}
