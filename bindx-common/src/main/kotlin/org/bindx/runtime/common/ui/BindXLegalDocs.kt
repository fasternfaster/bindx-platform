// Master legal documents live in bindx-hello/public/{privacy,terms,disclaimer}.html.
// This file mirrors the app-applicable text with website-only sections and references removed.
package org.bindx.runtime.common.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

data class BindXLegalDocument(
    val title: String,
    val metadata: String,
    val intro: String? = null,
    val sections: List<Pair<String, String>>,
)

val BINDX_PRIVACY_POLICY = BindXLegalDocument(
    title = "Privacy policy",
    metadata = "Effective date: 25 Nov 2026 · Last updated: 4 Dec 2026",
    intro = "This policy covers the Android apps BindX, BindX Manager and Spoke Chat (together, \"the apps\"). They are made by Lev Sterkis, an individual developer (\"I\", \"me\"). Questions: support@bindx.dev or a GitHub issue in the relevant repository.",
    sections = listOf(
        "The short version" to
            "• The apps have no accounts, and I don't run a server that receives your prompts, voice, photos or chats.\n" +
            "• Local models run on your phone. What you type, say or show a local model is processed on the device.\n" +
            "• BindX has no internet permission. It can use web API models only through BindX Manager, and only at endpoints you add. Every web API call is shown and recorded in BindX's local log.",
        "BindX (the runtime)" to
            "• On-device processing. Prompts, audio, images and generated output handled by local models stay on your phone.\n" +
            "• Local log. BindX keeps an on-device inference audit log (Room database plus BindX-owned media folders), controlled per app in BindX Inspector. When capture is enabled for an app, each turn records the app package and name, session/branch ID, capability (modality), route/model used, token counts, duration, applied settings/timings, and the prompt, system prompt and response text, along with references to any retained media (assistant TTS WAVs, attached image frames, generated images and, only if Keep user voice is on, user STT/mic WAVs). By default, general audit rows and retained media are kept for 14 days (configurable in BindX Settings from 0 = forever up to 90 days) and tool-call rows are kept for 1 day (configurable from 0 = forever up to 30 days); expired entries are pruned automatically when BindX starts, and you can view or delete individual turns, sessions or all history in BindX at any time. BindX also keeps a local rolling lifecycle telemetry file (battery_lifecycle.jsonl) of memory, battery, wake-lock and keep-warm events (no prompts or responses), capped at 2 MB (pruning the oldest ~50% of lines on rollover).\n" +
            "• Voice. Keeping user voice recordings is off by default. If you turn it on, recordings are stored only on your phone.\n" +
            "• Web API models. If you add a web API endpoint in BindX Manager (for example your own llama-server or a cloud AI provider), requests sent to that model, including their content, go to that endpoint. Web API access is on by default for each app so these models work; you can switch it off per app in BindX, and every call is recorded in the local log. The endpoint's operator handles that data under its own terms and privacy policy.",
        "BindX Manager" to
            "• Model downloads. When you download a model, Manager connects to the model host (for example Hugging Face), which receives your IP address and the files requested, under its own privacy policy.\n" +
            "• Web API endpoints. Endpoint configurations, API keys and any Hugging Face token you enter are stored locally on your phone using Android EncryptedSharedPreferences (AES-256-SIV keys and AES-256-GCM values) backed by an Android Keystore master key. Keys are sent only to the endpoint or model host you configured.",
        "Spoke Chat" to
            "Spoke Chat keeps your conversations, settings and memory on your phone. It is a separate app with its own permissions, including internet access for optional features such as web search, page fetching and MCP servers, and location access for its optional location tool. Optional web search sends the search query, standard HTTP headers and your IP address directly to DuckDuckGo (html.duckduckgo.com). Optional page fetching and web requests connect directly from your phone to the target site or server you or the model open (no BindX proxy), so that host receives your IP address, the requested URL, standard HTTP headers and any request payload. Optional MCP servers connect directly to the server addresses you configure.",
        "Other apps that use BindX" to
            "Apps made by other developers that connect to BindX are separate apps with their own permissions and privacy policies. This policy does not cover them.",
        "What I don't do" to
            "I don't sell personal data, don't use it for advertising, and don't receive the content you process with the apps. The apps bundle no third-party analytics or crash-reporting SDKs. If you install the apps through Google Play, Google Play and Android Vitals may share aggregated crash reports, ANRs and performance diagnostics with me in the Play Console according to your Android device's Usage & diagnostics setting and Google's privacy policy.\n\n" +
            "If you explicitly tap Report content on a generated response in Spoke Chat or BindX Manager, only the report you submit (app ID and version, model ID, modality, selected category, optional note, and an optional response snippet if you check the box) is sent to www.bindx.dev/api/report, stored in Cloudflare D1, and automatically deleted after 90 days (or sooner once 10,000 reports are reached).",
        "Children" to
            "The apps are not directed at children under 13 (or the higher minimum age required by local law, such as up to 16 in parts of the EEA and UK), and I don't knowingly collect their personal data.",
        "Your choices and rights" to
            "Because your data stays on your phone, you control it directly: clear the log or chats in the apps, switch off Web API access per app, or uninstall the apps to delete their local data. Depending on where you live you may have further rights; contact me at support@bindx.dev or a GitHub issue in the relevant repository and I'll help where I can.",
        "Changes" to
            "If this policy changes, the updated version will be published with a new date.",
    ),
)

val BINDX_TERMS_OF_USE = BindXLegalDocument(
    title = "Terms of use",
    metadata = "Effective date: 25 Nov 2026 · Last updated: 25 Nov 2026",
    intro = "These terms apply to the BindX, BindX Manager and Spoke Chat apps, made by Lev Sterkis, an individual developer. By using them you agree to these terms.",
    sections = listOf(
        "Licenses for the code" to
            "The source code is published under open-source licenses: bindx-open under Apache-2.0, and bindx-platform under GPL-3.0. Those licenses govern your use of the code. These terms cover the app builds I distribute.",
        "AI models are third-party works" to
            "Models you download or connect to are made by other publishers and come with their own licenses, some of which restrict commercial use. You are responsible for following the license of each model you use.",
        "Web API endpoints" to
            "If you connect a web API endpoint or cloud provider, your use of it is governed by that provider's terms, and any charges are between you and the provider.",
        "Acceptable use" to
            "Don't use the apps to break the law, infringe others' rights, or attack other people's systems.",
        "No warranty" to
            "The apps are provided \"as is\" and \"as available\", without warranties of any kind, express or implied, including fitness for a particular purpose and non-infringement. AI output can be wrong; see the disclaimer.",
        "Limitation of liability" to
            "The apps are provided free of charge and strictly \"as is.\" To the fullest extent permitted by applicable law, I am not liable for any direct, indirect, incidental, special, consequential, exemplary or punitive damages, or for any loss of data, profits, revenue, goodwill or device performance or functionality, arising out of or relating to your use of or inability to use the apps, any AI-generated output, or any third-party model, MCP server or web API endpoint — whether based on warranty, contract, tort (including negligence), strict liability or any other legal theory, and even if I have been advised of the possibility of such damages.\n\n" +
            "Because the apps are provided at no cost, my total cumulative liability for all claims arising out of or relating to them will not exceed the amount you paid me for them (zero). Some jurisdictions do not allow the exclusion or limitation of certain warranties or damages, so some of the above limitations may not apply to you; in that case, my liability is limited to the minimum extent permitted by law. Nothing in these terms excludes liability that cannot legally be excluded (such as for fraud or willful misconduct).",
        "Governing law" to
            "These terms are governed by the laws of the State of Maryland, United States.",
        "Changes and contact" to
            "I may update these terms; the new version will be published with a new date. Questions: support@bindx.dev or a GitHub issue in the relevant repository.",
    ),
)

val BINDX_DISCLAIMER = BindXLegalDocument(
    title = "Disclaimer",
    metadata = "Effective date: 25 Nov 2026 · Last updated: 25 Nov 2026",
    sections = listOf(
        "No warranty" to
            "BindX, BindX Manager and Spoke Chat are provided as is, without warranty of any kind. They are pre-release software made by one developer and may contain bugs.",
        "AI output can be wrong" to
            "Language, speech, vision and image models can produce inaccurate, incomplete, biased or offensive output. Don't rely on it for medical, legal, financial, safety or other important decisions, and check anything that matters.",
        "Device and performance" to
            "Running AI models uses storage, memory, battery and processing power, and can make a phone warm. BindX has been tested on a Galaxy S25 (Qualcomm Snapdragon 8 Elite) so far; results on other phones may differ.",
        "Third-party services and models" to
            "Models, model hosts and web API providers are third parties. I don't control them and am not responsible for their content, availability or terms.",
        "Trademarks" to
            "Android and Google Play are trademarks of Google LLC. Snapdragon and Qualcomm are trademarks of Qualcomm Incorporated. Galaxy is a trademark of Samsung Electronics Co., Ltd. Other names belong to their owners. BindX is not affiliated with or endorsed by these companies.",
    ),
)

@Composable
fun LegalDocumentDialog(
    document: BindXLegalDocument,
    onDismiss: () -> Unit,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val surfaceBg = if (isLight) Color(0xFFFDFEFE) else Color(0xFF1E1E1E)
    val titleColor = if (isLight) Color(0xFF141820) else Color.White
    val metaColor = if (isLight) Color(0xFF5A6675) else Color(0xFF9E9E9E)
    val dividerColor = if (isLight) Color(0xFFD0D7DE) else Color(0xFF333333)
    val bodyColor = if (isLight) Color(0xFF424E5C) else Color(0xFFCCCCCC)
    val accentBlue = if (isLight) Color(0xFF1565C0) else Color(0xFF00B0FF)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.86f),
            shape = RoundedCornerShape(16.dp),
            color = surfaceBg,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp),
            ) {
                Text(document.title, fontWeight = FontWeight.Bold, color = titleColor, fontSize = 18.sp)
                Spacer(modifier = Modifier.height(2.dp))
                Text(document.metadata, fontSize = 12.sp, color = metaColor)
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = dividerColor)
                Spacer(modifier = Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScrollWithIndicator(rememberScrollState())
                        .padding(end = 12.dp),
                ) {
                    Column {
                        if (document.intro != null) {
                            Text(
                                document.intro,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = bodyColor,
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                        }
                        document.sections.forEachIndexed { index, (heading, body) ->
                            if (index > 0) {
                                Spacer(modifier = Modifier.height(14.dp))
                            }
                            Text(
                                heading,
                                fontWeight = FontWeight.SemiBold,
                                color = accentBlue,
                                fontSize = 14.sp,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                body,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = bodyColor,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = dividerColor)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Close", color = accentBlue)
                    }
                }
            }
        }
    }
}
