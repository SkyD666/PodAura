package com.skyd.podaura.ui.screen.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.savedstate.serialization.SavedStateConfiguration
import com.skyd.compone.component.dialog.SliderWithLabelDialog
import com.skyd.compone.component.menu.ActionDropdownMenu
import com.skyd.compone.component.menu.DropdownMenuAction
import com.skyd.compone.component.menu.GroupedDropdownMenu
import com.skyd.compone.component.navigation.LocalNavBackStack
import com.skyd.compone.component.navigation.newNavBackStack
import com.skyd.compone.local.LocalWindowController
import com.skyd.compone.local.WindowController
import com.skyd.podaura.model.preference.BasePreference
import com.skyd.podaura.model.preference.data.delete.autodelete.AutoDeleteArticleMaxCountPreference
import com.skyd.podaura.model.preference.data.delete.autodelete.UseAutoDeletePreference
import com.skyd.podaura.ui.component.navigation.PodAuraSerializersModule
import com.skyd.podaura.ui.screen.settings.appearance.AppearanceRoute
import com.skyd.podaura.ui.screen.settings.data.autodelete.AutoDeleteScreen
import com.skyd.podaura.ui.screen.settings.language.AppLanguageRoute
import kotlinx.coroutines.CoroutineScope
import okio.Path.Companion.toPath
import org.jetbrains.compose.resources.stringResource
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.auto_delete_article_screen_delete_before
import podaura.shared.generated.resources.auto_delete_article_screen_delete_max_count
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class SettingsTemplatesAndMenuTest {

    private class FakePreference<T>(
        override val default: T,
        initial: T = default,
    ) : BasePreference<T>() {
        override val key: Preferences.Key<T>? = null
        var valueState by mutableStateOf(initial)
        val recorded = mutableListOf<T>()

        override fun put(scope: CoroutineScope, value: T) {
            recorded += value
            valueState = value
        }
    }

    @Test
    fun groupedDropdownMenuFiltersHiddenAndDispatchesClicks() = runComposeUiTest {
        var expanded by mutableStateOf(true)
        var dismissed = 0
        val clicks = mutableListOf<String>()

        setContent {
            MaterialTheme {
                GroupedDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = {
                        dismissed++
                        expanded = false
                    },
                ) {
                    listOf(
                        listOf(
                            DropdownMenuAction(
                                text = "Copy",
                                icon = Icons.Outlined.ContentCopy,
                                onClick = { clicks += "copy" },
                            ),
                            DropdownMenuAction(
                                text = "Hidden",
                                visible = false,
                                onClick = { clicks += "hidden" },
                            ),
                            DropdownMenuAction(
                                text = "Disabled",
                                enabled = false,
                                onClick = { clicks += "disabled" },
                            ),
                        ),
                        listOf(
                            DropdownMenuAction(
                                text = "KeepOpen",
                                dismissOnClick = false,
                                onClick = { clicks += "keep" },
                            ),
                        ),
                        listOf(
                            DropdownMenuAction.delete(
                                text = "DeleteItem",
                                onClick = { clicks += "delete" },
                            ),
                        ),
                    )
                }
            }
        }

        onNodeWithText("Hidden").assertDoesNotExist()
        onNodeWithText("Disabled").assertIsNotEnabled()
        onNodeWithText("DeleteItem").assertIsDisplayed()

        onNodeWithText("KeepOpen").performClick()
        runOnIdle {
            assertEquals(listOf("keep"), clicks)
            assertEquals(0, dismissed)
        }

        onNodeWithText("Copy").performClick()
        runOnIdle {
            assertEquals(listOf("keep", "copy"), clicks)
            assertEquals(1, dismissed)
        }
    }

    @Test
    fun groupedDropdownMenuAutoDismissesWhenAllActionsHidden() = runComposeUiTest {
        var expanded by mutableStateOf(true)
        var dismissed = 0

        setContent {
            MaterialTheme {
                GroupedDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = {
                        dismissed++
                        expanded = false
                    },
                ) {
                    listOf(
                        listOf(
                            DropdownMenuAction(
                                text = "Hidden",
                                visible = false,
                                onClick = {},
                            ),
                        ),
                    )
                }
            }
        }

        runOnIdle {
            assertEquals(false, expanded)
            assertEquals(1, dismissed)
        }
    }

    @Test
    fun actionDropdownMenuDismissesAndInvokesAction() = runComposeUiTest {
        var expanded by mutableStateOf(true)
        var clicked = 0

        setContent {
            MaterialTheme {
                ActionDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                ) {
                    listOf(
                        DropdownMenuAction(
                            text = "Rename",
                            onClick = { clicked++ },
                        ),
                    )
                }
            }
        }

        onNodeWithText("Rename").performClick()
        runOnIdle {
            assertEquals(1, clicked)
            assertEquals(false, expanded)
        }
    }

    @Test
    fun sliderWithLabelDialogSupportsOptionalResetDismissAndValidation() = runComposeUiTest {
        var confirmed: Float? = null
        var dismissed = 0

        setContent {
            MaterialTheme {
                val sliderState = rememberSliderState(
                    value = 8f,
                    trackRange = 0f..10f,
                )
                SliderWithLabelDialog(
                    onDismissRequest = { dismissed++ },
                    state = sliderState,
                    title = "Cache Limit",
                    label = { "${it.toInt()} MB" },
                    icon = null,
                    defaultValue = { 4f },
                    enableConfirm = { it <= 5f },
                    confirmText = "Apply",
                    showDismissButton = true,
                    dismissText = "Close",
                    onConfirm = { confirmed = it },
                )
            }
        }

        onNodeWithText("Cache Limit").assertIsDisplayed()
        onNodeWithText("8 MB").assertIsDisplayed()
        onNodeWithText("Apply").assertIsNotEnabled()
        onNodeWithText("Close").assertIsDisplayed()

        onNodeWithContentDescription("Reset").performClick()
        onNodeWithText("4 MB").assertIsDisplayed()
        onNodeWithText("Apply").assertIsEnabled()

        onNodeWithText("Apply").performClick()
        runOnIdle { assertEquals(4f, confirmed) }

        onNodeWithText("Close").performClick()
        runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun settingsTemplatesWireBackButtonDropdownElevationAndMinWidthDialogs() = runComposeUiTest {
        val choicePref = FakePreference(default = "a")
        val elevationPref = FakePreference(default = 0f, initial = 3f)
        val widthPref = FakePreference(default = 300f, initial = 360f)
        var backClicked = 0
        var onBackHandler by mutableStateOf<(() -> Unit)?>(null)
        var showElevationItem by mutableStateOf(true)

        setContent {
            val navBackStack = rememberNavBackStack(
                SavedStateConfiguration {
                    serializersModule = PodAuraSerializersModule
                },
                AppLanguageRoute,
            )
            CompositionLocalProvider(
                LocalNavBackStack provides newNavBackStack(navBackStack, parent = null),
                LocalWindowController provides WindowController(onClose = {}),
                choicePref.local provides choicePref.valueState,
                elevationPref.local provides elevationPref.valueState,
                widthPref.local provides widthPref.valueState,
            ) {
                MaterialTheme {
                    SettingsScreenScaffold(
                        title = "Demo Settings",
                        onBack = onBackHandler,
                    ) {
                        group {
                            item {
                                DropdownPreferenceSettingsItem(
                                    icon = null,
                                    text = "Mode",
                                    preference = choicePref,
                                    values = arrayOf("a", "b"),
                                    displayName = { if (it == "a") "Alpha" else "Beta" },
                                )
                            }
                            if (showElevationItem) {
                                item {
                                    TonalElevationSettingsItem(preference = elevationPref)
                                }
                            }
                            item {
                                ItemMinWidthSettingsItem(
                                    preference = widthPref,
                                    text = "Min Width",
                                )
                            }
                        }
                    }
                }
            }
        }

        onNodeWithText("Demo Settings").assertIsDisplayed()
        onNodeWithContentDescription("Back").assertDoesNotExist()
        onNodeWithText("Alpha").assertIsDisplayed()

        runOnIdle { onBackHandler = { backClicked++ } }
        onNodeWithContentDescription("Back").performClick()
        runOnIdle { assertEquals(1, backClicked) }

        onNodeWithText("Mode").performClick()
        onNodeWithText("Beta").performClick()
        runOnIdle { assertEquals(listOf("b"), choicePref.recorded) }
        onNodeWithText("Beta").assertIsDisplayed()

        onNodeWithText("Tonal elevation").performClick()
        onNodeWithContentDescription("Reset").assertIsDisplayed()
        // Removing the LazyColumn row while its dialog is open must keep the hosted dialog alive
        // and able to save using the page-scoped coroutine scope.
        runOnIdle { showElevationItem = false }
        onNodeWithContentDescription("Reset").performClick()
        onNodeWithText("OK").performClick()
        runOnIdle { assertEquals(listOf(0f), elevationPref.recorded) }

        // Restoring the row must not auto-reopen the dismissed dialog.
        runOnIdle { showElevationItem = true }
        onNodeWithContentDescription("Reset").assertDoesNotExist()

        onNodeWithText("Min Width").performClick()
        onNodeWithContentDescription("Reset").performClick()
        onNodeWithText("OK").performClick()
        runOnIdle { assertEquals(listOf(300f), widthPref.recorded) }
    }

    @Test
    fun settingsScreenScaffoldDefaultBackPopsNavBackStack() = runComposeUiTest {
        var stackSize = 0

        setContent {
            val rawBackStack = rememberNavBackStack(
                SavedStateConfiguration {
                    serializersModule = PodAuraSerializersModule
                },
                AppearanceRoute,
                AppLanguageRoute,
            )
            stackSize = rawBackStack.size
            CompositionLocalProvider(
                LocalNavBackStack provides newNavBackStack(rawBackStack, parent = null),
                LocalWindowController provides WindowController(onClose = {}),
            ) {
                MaterialTheme {
                    SettingsScreenScaffold(title = "Sub Settings") {
                        group {}
                    }
                }
            }
        }

        runOnIdle { assertEquals(2, stackSize) }
        onNodeWithContentDescription("Back").performClick()
        runOnIdle { assertEquals(1, stackSize) }
    }

    @Test
    fun autoDeleteMaxCountDialogShowsMaxCountTitle() = runComposeUiTest {
        val tempDir = Files.createTempDirectory("podaura-autodelete-test-")
        val prefFile = tempDir.resolve("test.preferences_pb").toFile()
        val testDataStore = PreferenceDataStoreFactory.createWithPath(
            produceFile = { prefFile.absolutePath.toPath() },
        )
        startKoin {
            modules(module { single<DataStore<Preferences>> { testDataStore } })
        }
        try {
            var maxCountTitle = ""
            var deleteBeforeTitle = ""

            setContent {
                val navBackStack = rememberNavBackStack(
                    SavedStateConfiguration {
                        serializersModule = PodAuraSerializersModule
                    },
                    AppLanguageRoute,
                )
                CompositionLocalProvider(
                    LocalNavBackStack provides newNavBackStack(navBackStack, parent = null),
                    LocalWindowController provides WindowController(onClose = {}),
                    UseAutoDeletePreference.local provides true,
                    AutoDeleteArticleMaxCountPreference.local provides 500,
                ) {
                    MaterialTheme {
                        maxCountTitle = stringResource(Res.string.auto_delete_article_screen_delete_max_count)
                        deleteBeforeTitle = stringResource(Res.string.auto_delete_article_screen_delete_before)
                        AutoDeleteScreen()
                    }
                }
            }

            onNodeWithText(maxCountTitle).performClick()
            onAllNodesWithText(maxCountTitle).assertCountEquals(2)
            onAllNodesWithText(deleteBeforeTitle).assertCountEquals(1)
            onNodeWithText("Cancel").performClick()
            onAllNodesWithText(maxCountTitle).assertCountEquals(1)
        } finally {
            stopKoin()
            prefFile.delete()
            tempDir.toFile().delete()
        }
    }
}
