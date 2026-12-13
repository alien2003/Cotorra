package io.github.alien2003.cotorra.phone

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/** The merged manifest the app is built with (Robolectric reads the debug merged manifest). */
@RunWith(AndroidJUnit4::class)
class ManifestTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun noNetworkPermission() {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val requested = info.requestedPermissions.orEmpty().toList()
        assertFalse("INTERNET must not be requested: $requested", "android.permission.INTERNET" in requested)
        assertFalse("ACCESS_NETWORK_STATE must not be requested: $requested", "android.permission.ACCESS_NETWORK_STATE" in requested)
    }

    @Test
    fun watchAndPhoneShareTheApplicationId() {
        // The Wearable Data Layer only connects apps with the same package name and signature (ADR 0003).
        assertEquals("io.github.alien2003.cotorra", context.packageName)
    }
}
