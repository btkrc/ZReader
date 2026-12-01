/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.bookshelf

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import com.zkryn.reader.R
import com.zkryn.reader.ui.theme.LocalNightTheme

internal enum class InfoPage(val title: Int) {
    ABOUT(R.string.about), PROJECT_LICENSE(R.string.project_license),
    LICENSES(R.string.third_party_licenses), SUPPORT(R.string.support_development)
}

@Composable
internal fun AboutPage(page: InfoPage, navigate: (InfoPage) -> Unit, back: () -> Unit) {
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false, dismissOnClickOutside = false)) {
        val view = LocalView.current
        val window = (view.parent as DialogWindowProvider).window
        val night = LocalNightTheme.current
        SideEffect {
            window.setWindowAnimations(0)
            window.clearFlags(FLAG_DIM_BEHIND)
            if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
            val bars = WindowCompat.getInsetsController(window, view)
            bars.isAppearanceLightStatusBars = !night
            bars.isAppearanceLightNavigationBars = !night
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = back) { Text(stringResource(R.string.back)) }
                    Text(stringResource(page.title), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                }
                key(page) {
                    Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        when (page) {
                            InfoPage.ABOUT -> AppInfo(navigate)
                            InfoPage.PROJECT_LICENSE -> LicenseText(R.raw.gpl_3_0)
                            InfoPage.LICENSES -> LicenseInfo()
                            InfoPage.SUPPORT -> SupportInfo()
                        }
                    }
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun AppInfo(navigate: (InfoPage) -> Unit) {
    val context = LocalContext.current
    val name = stringResource(R.string.app_name)
    val website = stringResource(R.string.official_website_url)
    val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Image(painterResource(R.drawable.zreader_logo), contentDescription = null, modifier = Modifier.size(72.dp))
        Text(name, style = MaterialTheme.typography.titleLarge)
        version?.let { Text(stringResource(R.string.about_version, it), style = MaterialTheme.typography.bodySmall) }
    }
    Text(stringResource(R.string.about_description, name))
    Text(stringResource(R.string.about_developer, stringResource(R.string.developer_name)))
    Text(stringResource(R.string.project_copyright))
    Column {
        Text(stringResource(R.string.official_website), style = MaterialTheme.typography.titleSmall)
        TextButton(onClick = {
            val open = Intent(Intent.ACTION_VIEW, website.toUri()).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
            }
            try {
                context.startActivity(open)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.browser_unavailable, Toast.LENGTH_SHORT).show()
            }
        }) { Text(website) }
    }
    Column {
        Text(stringResource(R.string.project_license), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.project_license_name))
        Text(stringResource(R.string.project_license_notice), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { navigate(InfoPage.PROJECT_LICENSE) }) { Text(stringResource(R.string.project_license_view)) }
        TextButton(onClick = { navigate(InfoPage.LICENSES) }) { Text(stringResource(R.string.third_party_licenses)) }
    }
    TextButton(onClick = { navigate(InfoPage.SUPPORT) }) { Text(stringResource(R.string.support_development)) }
}

@Composable
private fun LicenseInfo() {
    Text(stringResource(R.string.third_party_notices), style = MaterialTheme.typography.titleMedium)
    LicenseText(R.raw.third_party_notices)
    Text(stringResource(R.string.third_party_components))
    LicenseText(R.raw.apache_license_2_0)
    Text(stringResource(R.string.protobuf_license), style = MaterialTheme.typography.titleMedium)
    LicenseText(R.raw.protobuf_bsd_3_clause)
    Text(stringResource(R.string.re2j_license), style = MaterialTheme.typography.titleMedium)
    LicenseText(R.raw.re2j_bsd_3_clause)
}

@Composable
private fun LicenseText(@androidx.annotation.RawRes resource: Int) {
    val context = LocalContext.current
    val license = remember(context, resource) {
        context.resources.openRawResource(resource).bufferedReader().use { it.readText() }
    }
    SelectionContainer { Text(license, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun SupportInfo() {
    val context = LocalContext.current
    val address = stringResource(R.string.support_eth_address)
    val network = stringResource(R.string.support_network)
    Text(stringResource(R.string.support_statement))
    Text(stringResource(R.string.support_networks), style = MaterialTheme.typography.titleMedium)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BoxWithConstraints(Modifier.widthIn(max = 224.dp).fillMaxWidth().aspectRatio(1f).background(Color.White)) {
            // 原图紧贴边缘，为 29 模块的二维码补足四个模块宽的扫描留白。
            Image(painterResource(R.drawable.eth), stringResource(R.string.support_qr_description, network),
                Modifier.fillMaxSize().padding(maxWidth * (4f / 37f)))
        }
        Text(stringResource(R.string.support_address), style = MaterialTheme.typography.titleSmall)
        SelectionContainer { Text(address, Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
        TextButton(onClick = {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText(network, address))
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, R.string.support_copied, Toast.LENGTH_SHORT).show()
        }) { Text(stringResource(R.string.support_copy_address)) }
    }
}
