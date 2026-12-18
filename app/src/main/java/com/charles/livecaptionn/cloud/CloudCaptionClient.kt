package com.charles.livecaptionn.cloud

/** Each start/resume obtains a new single-use ticket after explicit session consent. */
class CloudCaptionClient(private val ticket: suspend () -> String?) {
    private val transport = RelayTransport()

    fun createSession(
        task: CloudCaptionTask,
        language: String,
        onEvent: (CloudCaptionEvent) -> Unit,
    ): CloudCaptionSession = RelaySession(task, language, ticket, transport, onEvent)
}
