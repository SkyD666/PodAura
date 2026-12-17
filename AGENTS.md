# Model Autonomy in Nano

In this section, “the model” means the language model Nano calls at runtime during an in-app conversation. This design rule does not govern how the coding agent reading this file handles development tasks.

Nano's primary design rule is that the model controls the entire course of a request, from the first user message through the final reply. It decides whether to query or act, which tools to use and in what order, when to change course, when to ask the user, and when to answer. This applies to errors and follow-up choices as well as successful operations.

Expose application data and operations as tools. Kotlin validates arguments against current app state, executes the requested operation, and returns what happened. When an operation cannot run, return the reason so the model can decide what to do next. Reserve mandatory user confirmation for dangerous operations such as deleting a playlist.

Keep ordinary workflows open at every step. For example, when a user identifies a playlist by ID, the edit tool can check the ID directly. Requiring the model to call a lookup first imposes an unnecessary sequence. Likewise, a card can offer buttons while the model remains free to query another list, take another requested action, or reply in its own words.

# Code Questions and Verification

- Treat questions about what code does, why it exists, or whether it is necessary as requests for an explanation. Read the implementation and its callers, then answer. Make edits when the user asks for a change.
- For small changes, inspect the diff, definitions, and affected call sites. Run tests for a small change only when the user asks. For large changes, run the relevant tests and independent review at final delivery. A focused Gradle test still counts as a test.

# Kotlin Code Style

Apply these rules when adding or modifying Kotlin code in this project:

1. Use braces for `if` and `else` branches whose bodies span multiple lines, including multiline function calls, composable calls, and calls with lambdas. Never place a multiline body directly after an unbraced branch.
2. When a `Modifier` has multiple chained calls, put `Modifier` on its own line and each call on a separate line. A single call may remain on one line.
3. Do not use semicolons to place multiple statements on one line. Put each statement on its own line.
4. When a function or constructor call has many arguments, use named arguments (`parameterName = value`) for every argument. Do not mix positional and named arguments in such calls.

Preserve existing user changes and avoid reformatting unrelated files.

# Class References

In all source code, use imports and simple class names when there is no naming conflict. Do not use package-qualified class names unless necessary to resolve a naming conflict.

# Package Organization

Do not create a subpackage for a single file. Keep that file in its parent package, and introduce a subpackage only when it groups multiple related files. Do not create extra files merely to justify a subpackage.

# Database Naming

Follow the existing Room schema conventions when adding tables and columns:

- Use singular PascalCase table names, such as `Article`, `TranslationProfile`, and `ConversationTurn`, and lowerCamelCase column names, such as `articleId`, `createdAt`, and `modelConfigId`.
- Define table names as `*_TABLE_NAME` constants and column names as `*_COLUMN` constants. Reference these constants in Room annotations, DAO queries, foreign keys, and indices, following nearby code.
- Follow Room's existing default index naming pattern (`index_<TableName>_<columnName>...`); migration SQL must use the same names as the schema.
- Preserve existing schema names and legacy exceptions. Do not rename unrelated tables or columns to enforce these conventions.

# Persisted Data Compatibility

Base compatibility on formats written by released versions and on explicit external contracts. For fields introduced only in unreleased work, rename the Kotlin property and serialized key together unless a contract or a user request requires retaining the development format.

# Shared API Boundaries

- Name public contracts in `shared-api` and their implementations in `shared` for the domain object the caller operates on. For example, `IPlaylistRepository` manages saved playlists and their contents, and `IPlayerController` operates the player and its current queue. Reserve caller-specific names such as `Assistant`, `Nano`, and `Koog` for the integration.
- Register domain services so ordinary app callers can resolve and use them without installing Nano. Return domain data and outcomes, such as a conflict with the current sort order. Keep prompts, conversation turns, and confirmation UI in `nano`, with plugin wiring in `platform`.
