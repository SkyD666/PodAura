package com.skyd.podaura.nano.capabilities.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.skyd.nano.resources.Res
import com.skyd.nano.resources.nano_download_failed
import com.skyd.nano.resources.nano_download_file_link_required
import com.skyd.nano.resources.nano_download_limit
import com.skyd.nano.resources.nano_download_link_check_failed
import com.skyd.nano.resources.nano_download_missing_attachment
import com.skyd.nano.resources.nano_download_no_match
import com.skyd.nano.resources.nano_download_open
import com.skyd.nano.resources.nano_download_result
import com.skyd.nano.resources.nano_download_submitting
import com.skyd.nano.resources.nano_download_unavailable_article
import com.skyd.nano.resources.nano_download_unconfirmed
import com.skyd.podaura.nano.core.AssistantAction
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.ui.AssistantCapabilityUi
import org.jetbrains.compose.resources.stringResource

internal object DownloadUi : AssistantCapabilityUi {
    override fun supports(content: AssistantContent) = content is DownloadContent

    override fun itemKeys(
        turnId: String,
        content: AssistantContent,
        showFallbackText: Boolean,
    ): List<String> {
        if (content !is DownloadContent) return emptyList()
        return buildList {
            if (content.submissions.isNotEmpty()) add("$turnId-download")
            content.issues.indices.forEach { add("$turnId-download-issue-$it") }
        }
    }

    override fun LazyListScope.render(
        turnId: String,
        content: AssistantContent,
        showFallbackText: Boolean,
        formatDate: (Long) -> String,
        onAction: (AssistantAction) -> Unit,
    ) {
        if (content !is DownloadContent) return
        val messageId = turnId.substringBefore('-').toLong()
        if (content.submissions.isNotEmpty()) {
            item(key = "$turnId-download") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    content.submissions.forEach { submission ->
                        Text(
                            text = submissionText(submission),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    TextButton(
                        onClick = {
                            onAction(
                                OpenDownloads(
                                    originTurnId = content.originTurnId ?: messageId,
                                    submissionIds = content.submissions.map { it.id },
                                )
                            )
                        },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(stringResource(Res.string.nano_download_open))
                    }
                }
            }
        }
        content.issues.forEachIndexed { index, issue ->
            item(key = "$turnId-download-issue-$index") {
                Text(text = issueText(issue), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun submissionText(submission: DownloadSubmission): String {
    val receipt = submission.receipt
    return when {
        receipt != null -> {
            val result = stringResource(
                Res.string.nano_download_result,
                receipt.added,
                receipt.existing,
                receipt.failed,
            )
            if (receipt.limitExceeded) {
                stringResource(
                    Res.string.nano_download_limit,
                    receipt.matchedCount,
                    receipt.remainingCount,
                ) + "\n" + result
            } else {
                result
            }
        }

        submission.state == DownloadSubmissionState.SUBMITTING ->
            stringResource(Res.string.nano_download_submitting)

        submission.state == DownloadSubmissionState.FAILED ->
            stringResource(Res.string.nano_download_failed, submission.requestedCount)

        else -> stringResource(Res.string.nano_download_unconfirmed)
    }
}

@Composable
private fun issueText(issue: DownloadIssue): String = when (issue.kind) {
    DownloadIssueKind.MISSING_ATTACHMENT -> stringResource(
        Res.string.nano_download_missing_attachment,
        issue.title,
    )

    DownloadIssueKind.FILE_LINK_REQUIRED ->
        stringResource(Res.string.nano_download_file_link_required)

    DownloadIssueKind.LINK_CHECK_FAILED ->
        stringResource(Res.string.nano_download_link_check_failed)

    DownloadIssueKind.ARTICLE_UNAVAILABLE -> stringResource(
        Res.string.nano_download_unavailable_article,
        issue.title,
    )

    DownloadIssueKind.NO_MATCH -> stringResource(Res.string.nano_download_no_match)
}
