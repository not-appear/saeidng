package com.v2ray.ang.ui.mobile

import android.os.Bundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.extension.toastSuccess
import com.v2ray.ang.handler.DiagnosticsManager
import com.v2ray.ang.handler.ProtocolFamily
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** SaeidNG: diagnostics screen ported from SaeidN, see [DiagnosticsManager]. */
class DiagnosticsActivity : BaseComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    @Composable
    override fun ScreenContent() {
        DiagnosticsScreen(onBackClick = { finish() })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(onBackClick: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<DiagnosticsManager.Report?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scrollState = rememberScrollState()

    val reportText = report?.let { buildReportText(it) }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.diag_title),
                onBackClick = onBackClick,
                isLoading = running
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
                .verticalScrollbar(scrollState)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.diag_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        if (running) {
                            job?.cancel()
                            running = false
                        } else {
                            running = true
                            job = scope.launch {
                                try {
                                    report = DiagnosticsManager.run()
                                } finally {
                                    running = false
                                }
                            }
                        }
                    }
                ) {
                    Text(
                        stringResource(
                            if (running) R.string.action_stop_test else R.string.diag_run
                        )
                    )
                }
                OutlinedButton(
                    enabled = reportText != null,
                    onClick = {
                        reportText?.let {
                            Utils.setClipboard(context, it)
                            context.toastSuccess(R.string.diag_copied)
                        }
                    }
                ) {
                    Text(stringResource(R.string.diag_copy_report))
                }
            }
            if (running) {
                Text(
                    text = stringResource(R.string.diag_running),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            report?.let { DiagnosticsSections(it) }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun verdictText(verdict: DiagnosticsManager.Verdict): String = stringResource(
    when (verdict) {
        DiagnosticsManager.Verdict.OK -> R.string.diag_verdict_ok
        DiagnosticsManager.Verdict.SUSPECT -> R.string.diag_verdict_suspect
        DiagnosticsManager.Verdict.FAIL -> R.string.diag_verdict_fail
        DiagnosticsManager.Verdict.NA -> R.string.diag_verdict_na
    }
)

@Composable
private fun verdictColor(verdict: DiagnosticsManager.Verdict): Color = when (verdict) {
    DiagnosticsManager.Verdict.OK -> Color(0xFF2E7D32)
    DiagnosticsManager.Verdict.SUSPECT -> Color(0xFFEF6C00)
    DiagnosticsManager.Verdict.FAIL -> MaterialTheme.colorScheme.error
    DiagnosticsManager.Verdict.NA -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun SectionCard(
    title: String,
    verdict: DiagnosticsManager.Verdict,
    detail: String,
    explanation: String?
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    verdictText(verdict),
                    style = MaterialTheme.typography.titleMedium,
                    color = verdictColor(verdict)
                )
            }
            Text(detail, style = MaterialTheme.typography.bodyMedium)
            if (explanation != null) {
                Text(
                    explanation,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun familyLabel(family: ProtocolFamily): String = stringResource(
    when (family) {
        ProtocolFamily.REALITY_TLS -> R.string.diag_family_reality
        ProtocolFamily.TLS -> R.string.diag_family_tls
        ProtocolFamily.PLAIN_TCP -> R.string.diag_family_plain
        ProtocolFamily.UDP -> R.string.diag_family_udp
        ProtocolFamily.OTHER -> R.string.diag_family_other
    }
)

@Composable
private fun reachableText(ok: Boolean): String =
    stringResource(if (ok) R.string.diag_reachable else R.string.diag_unreachable)

@Composable
private fun DiagnosticsSections(report: DiagnosticsManager.Report) {
    SectionCard(
        title = stringResource(R.string.diag_section_dns),
        verdict = report.dns.verdict,
        detail = stringResource(
            R.string.diag_dns_detail,
            reachableText(report.dns.systemOk),
            reachableText(report.dns.dohOk)
        ),
        explanation = stringResource(
            if (report.dns.verdict == DiagnosticsManager.Verdict.SUSPECT) {
                R.string.diag_dns_poisoned
            } else {
                R.string.diag_dns_ok
            }
        )
    )
    SectionCard(
        title = stringResource(R.string.diag_section_sni),
        verdict = report.sni.verdict,
        detail = stringResource(
            R.string.diag_sni_detail,
            reachableText(report.sni.controlOk),
            reachableText(report.sni.filteredOk)
        ),
        explanation = stringResource(
            if (report.sni.verdict == DiagnosticsManager.Verdict.SUSPECT) {
                R.string.diag_sni_blocked
            } else {
                R.string.diag_sni_ok
            }
        )
    )
    val familiesDetail = if (report.families.isEmpty()) {
        stringResource(R.string.diag_protocols_none)
    } else {
        val familyLines = mutableListOf<String>()
        for (result in report.families) {
            familyLines += stringResource(
                R.string.diag_family_result,
                familyLabel(result.family),
                result.reachable,
                result.sampled
            )
        }
        familyLines.joinToString("\n")
    }
    val familiesVerdict = when {
        report.families.isEmpty() -> DiagnosticsManager.Verdict.NA
        report.families.all { it.reachable > 0 } -> DiagnosticsManager.Verdict.OK
        report.families.any { it.reachable > 0 } -> DiagnosticsManager.Verdict.SUSPECT
        else -> DiagnosticsManager.Verdict.FAIL
    }
    SectionCard(
        title = stringResource(R.string.diag_section_protocols),
        verdict = familiesVerdict,
        detail = familiesDetail,
        explanation = null
    )
    SectionCard(
        title = stringResource(R.string.diag_section_early_drop),
        verdict = report.earlyDrop.verdict,
        detail = stringResource(
            R.string.diag_early_detail,
            reachableText(report.earlyDrop.completed)
        ),
        explanation = stringResource(
            if (report.earlyDrop.completed) R.string.diag_early_ok
            else R.string.diag_early_suspect
        )
    )
    SectionCard(
        title = stringResource(R.string.diag_section_vpn),
        verdict = report.vpn.verdict,
        detail = stringResource(
            R.string.diag_vpn_detail,
            reachableText(report.vpn.proxyFetchOk),
            report.vpn.exitIp ?: stringResource(R.string.diag_unknown)
        ),
        explanation = stringResource(
            if (report.vpn.proxyFetchOk) R.string.diag_vpn_ok else R.string.diag_vpn_fail
        )
    )
}

/** Plain-text report for the clipboard; verdicts and counts only, no addresses. */
@Composable
private fun buildReportText(report: DiagnosticsManager.Report): String {
    val lines = mutableListOf<String>()
    lines += stringResource(R.string.diag_title)
    lines += "${stringResource(R.string.diag_section_dns)}: ${verdictText(report.dns.verdict)} " +
        "(${stringResource(R.string.diag_dns_detail, reachableText(report.dns.systemOk), reachableText(report.dns.dohOk))})"
    lines += "${stringResource(R.string.diag_section_sni)}: ${verdictText(report.sni.verdict)} " +
        "(${stringResource(R.string.diag_sni_detail, reachableText(report.sni.controlOk), reachableText(report.sni.filteredOk))})"
    lines += "${stringResource(R.string.diag_section_protocols)}:"
    for (result in report.families) {
        lines += "  " + stringResource(
            R.string.diag_family_result,
            familyLabel(result.family),
            result.reachable,
            result.sampled
        )
    }
    lines += "${stringResource(R.string.diag_section_early_drop)}: ${verdictText(report.earlyDrop.verdict)}"
    lines += "${stringResource(R.string.diag_section_vpn)}: ${verdictText(report.vpn.verdict)} " +
        "(${stringResource(R.string.diag_vpn_detail, reachableText(report.vpn.proxyFetchOk), report.vpn.exitIp ?: stringResource(R.string.diag_unknown))})"
    return lines.joinToString("\n")
}
