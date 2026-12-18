// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.ui.about

import android.app.Application
import io.github.benjamin_aicheler.lastmeeting.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class OpenSourceNoticesTest {

    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun bundledAgplTextMatchesRepositoryLicenseFile() {
        // The in-app copy is what end users receive with the APK; it must not drift from LICENSE.
        val repositoryLicense = File("../LICENSE").readText(Charsets.UTF_8)

        assertEquals(repositoryLicense, context.readLicenseText(LicenseKind.AGPL_3_0_OR_LATER))
    }

    @Test
    fun appIsListedFirstUnderAgplOrLater() {
        val first = OPEN_SOURCE_NOTICES.first()

        assertEquals(R.string.app_name, first.nameRes)
        assertEquals(LicenseKind.AGPL_3_0_OR_LATER, first.license)
    }

    @Test
    fun everyNoticeResolvesNonBlankTexts() {
        for (notice in OPEN_SOURCE_NOTICES) {
            val name = context.getString(notice.nameRes)
            assertTrue("name of $notice", name.isNotBlank())
            assertTrue("copyright of $name", context.getString(notice.copyrightRes).startsWith("Copyright"))
            assertTrue("license name of $name", context.getString(notice.license.nameRes).isNotBlank())
            assertTrue("license text of $name", context.readLicenseText(notice.license).isNotBlank())
        }
    }

    @Test
    fun everyBundledLicenseKindIsUsedAndIdentifiesItsLicense() {
        assertEquals(LicenseKind.entries.toSet(), OPEN_SOURCE_NOTICES.map { it.license }.toSet())

        assertTrue(
            context.readLicenseText(LicenseKind.AGPL_3_0_OR_LATER)
                .startsWith("                    GNU AFFERO GENERAL PUBLIC LICENSE\n                       Version 3")
        )
        assertTrue(
            context.readLicenseText(LicenseKind.APACHE_2_0)
                .contains("Apache License\n                           Version 2.0, January 2004")
        )
        // BSD-3-Clause requires binary redistributions to reproduce the copyright notice itself.
        val bsd = context.readLicenseText(LicenseKind.BSD_3_CLAUSE_PROTOBUF)
        assertTrue(bsd.startsWith("Copyright 2008 Google Inc."))
        assertTrue(bsd.contains("Redistributions in binary form must reproduce the above"))
    }
}
