# User input and model responsibilities

Before implementing a decision in Kotlin, ask whether a capable model could make a better choice from the conversation and available data. If a fixed rule would override that judgment, expose the relevant data to the model and validate its choice in Kotlin.

Give the user's natural-language messages to the model. The model chooses the capability, interprets references and constraints, supplies structured arguments, and asks the user for clarification when needed.

Do not parse the user's words in Kotlin or scan earlier user messages for arguments. Do not use regular expressions, keyword lists, hard-coded phrases, or string matching to infer intent, extract links, interpret dates or ordinals, or rank candidates against the user's wording.

Use Kotlin to validate structured arguments against application data, check resource availability, and persist and execute accepted actions. Give the model the verified outcome and allowed next actions when it needs to explain a result or ask for a choice. Test these boundaries with structured responses from the project's local model substitutes.

# Chat state and design decisions

Before extending a shared interface or storing another field, trace one user action from its input to the visible result. Use that same path to explain a field or design decision. Identify who produces and consumes the data and the first mapping that loses anything required.

Load conversation data through `NanoIntent` and render it from `NanoState`, following the [chat screen](src/commonMain/kotlin/com/skyd/podaura/nano/ui/screen/chat/NanoScreen.kt). When paging a card, keep its full result on the original turn and let the UI change the displayed range.
