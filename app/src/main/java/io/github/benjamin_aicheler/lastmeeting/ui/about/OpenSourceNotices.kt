// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.ui.about

import android.content.Context
import androidx.annotation.RawRes
import androidx.annotation.StringRes
import io.github.benjamin_aicheler.lastmeeting.R

/** License texts bundled with the APK, so recipients get them along with the binary. */
internal enum class LicenseKind(@param:StringRes val nameRes: Int, @param:RawRes val textRes: Int) {
    AGPL_3_0_OR_LATER(R.string.license_name_agpl_3_0_or_later, R.raw.license_agpl_3_0),
    APACHE_2_0(R.string.license_name_apache_2_0, R.raw.license_apache_2_0),
    BSD_3_CLAUSE_PROTOBUF(R.string.license_name_bsd_3_clause, R.raw.license_bsd_3_protobuf)
}

internal data class OpenSourceNotice(
    @param:StringRes val nameRes: Int,
    @param:StringRes val copyrightRes: Int,
    val license: LicenseKind
)

/**
 * The app itself followed by every third-party component on the release runtime classpath.
 *
 * Hand-maintained on purpose (no license-plugin dependency): update it whenever a runtime
 * dependency is added or removed (`./gradlew :app:dependencies --configuration releaseRuntimeClasspath`).
 */
internal val OPEN_SOURCE_NOTICES: List<OpenSourceNotice> = listOf(
    OpenSourceNotice(R.string.app_name, R.string.about_copyright, LicenseKind.AGPL_3_0_OR_LATER),
    OpenSourceNotice(R.string.notice_name_androidx, R.string.notice_copyright_androidx, LicenseKind.APACHE_2_0),
    OpenSourceNotice(R.string.notice_name_kotlin, R.string.notice_copyright_kotlin, LicenseKind.APACHE_2_0),
    OpenSourceNotice(
        R.string.notice_name_jetbrains_annotations,
        R.string.notice_copyright_jetbrains_annotations,
        LicenseKind.APACHE_2_0
    ),
    OpenSourceNotice(R.string.notice_name_okhttp, R.string.notice_copyright_okhttp, LicenseKind.APACHE_2_0),
    OpenSourceNotice(R.string.notice_name_guava, R.string.notice_copyright_guava, LicenseKind.APACHE_2_0),
    OpenSourceNotice(R.string.notice_name_jspecify, R.string.notice_copyright_jspecify, LicenseKind.APACHE_2_0),
    OpenSourceNotice(
        R.string.notice_name_protobuf,
        R.string.notice_copyright_protobuf,
        LicenseKind.BSD_3_CLAUSE_PROTOBUF
    )
)

internal fun Context.readLicenseText(license: LicenseKind): String =
    resources.openRawResource(license.textRes).bufferedReader(Charsets.UTF_8).use { it.readText() }
