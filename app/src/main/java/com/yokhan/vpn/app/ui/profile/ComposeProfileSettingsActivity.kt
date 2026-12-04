package com.yokhan.gates.app.ui.profile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.yokhan.gates.shared.ui.form.YokhanFormEvent
import com.yokhan.gates.shared.ui.form.YokhanFormField
import com.yokhan.gates.shared.ui.form.YokhanFormOption
import com.yokhan.gates.shared.ui.form.YokhanFormScreen
import com.yokhan.gates.shared.ui.form.YokhanFormState
import com.yokhan.gates.shared.ui.form.hasBlockingValidationErrors
import com.yokhan.gates.shared.ui.form.withFieldEvent
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher

abstract class ComposeProfileSettingsActivity<T : AbstractBean> : ProfileSettingsActivity<T>() {

    private val formStateHolder = mutableStateOf<YokhanFormState?>(null)

    final override fun useComposeProfileForm(): Boolean = true

    final override fun showsToolbarApplyAction(): Boolean = false

    final override fun onApplyRequested() {
        val current = formStateHolder.value ?: buildFormState()
        val validated = validateFormState(current)
        formStateHolder.value = validated
        if (validated.hasBlockingValidationErrors()) {
            return
        }
        saveForm(validated)
    }

    @Composable
    final override fun ComposeProfileContent() {
        val initialState = remember {
            validateFormState(buildFormState()).also { formStateHolder.value = it }
        }
        val formState = formStateHolder.value ?: initialState
        YokhanFormScreen(
            state = formState,
            onEvent = { event ->
                when (event) {
                    YokhanFormEvent.Save -> saveForm(formState)
                    YokhanFormEvent.Cancel,
                    YokhanFormEvent.Reset,
                    -> cancelForm()

                    else -> {
                        val updated = validateFormState(formState.withFieldEvent(event))
                        formStateHolder.value = updated
                        writeFormStateToCache(updated)
                    }
                }
            },
        )
    }

    protected abstract fun buildFormState(): YokhanFormState

    protected abstract fun writeFormStateToCache(state: YokhanFormState)

    protected open fun validateFormState(state: YokhanFormState): YokhanFormState = state

    protected open fun saveForm(state: YokhanFormState) {
        writeFormStateToCache(state.copy(dirty = true))
        runOnDefaultDispatcher { saveAndExit() }
    }

    protected open fun cancelForm() {
        DataStore.dirty = false
        finish()
    }

    protected fun YokhanFormState.textValue(id: String): String {
        val field = sections.asSequence()
            .flatMap { it.fields.asSequence() }
            .firstOrNull { it.id == id }
        return when (field) {
            is YokhanFormField.Text -> field.value
            is YokhanFormField.Number -> field.value
            is YokhanFormField.Port -> field.value
            else -> ""
        }
    }

    protected fun YokhanFormState.passwordValue(id: String): String {
        return sections.asSequence()
            .flatMap { it.fields.asSequence() }
            .filterIsInstance<YokhanFormField.Password>()
            .firstOrNull { it.id == id }
            ?.value
            .orEmpty()
    }

    protected fun YokhanFormState.switchValue(id: String): Boolean {
        return sections.asSequence()
            .flatMap { it.fields.asSequence() }
            .filterIsInstance<YokhanFormField.Switch>()
            .firstOrNull { it.id == id }
            ?.checked
            ?: false
    }

    protected fun YokhanFormState.selectValue(id: String): String {
        return sections.asSequence()
            .flatMap { it.fields.asSequence() }
            .filterIsInstance<YokhanFormField.Select>()
            .firstOrNull { it.id == id }
            ?.selectedOptionId
            .orEmpty()
    }

    protected fun arrayOptions(entriesResId: Int, valuesResId: Int = entriesResId): List<YokhanFormOption> {
        val entries = resources.getStringArray(entriesResId)
        val values = resources.getStringArray(valuesResId)
        return values.mapIndexed { index, value ->
            YokhanFormOption(
                id = value,
                label = entries.getOrNull(index) ?: value,
            )
        }
    }

    protected fun cacheString(key: String): String {
        return DataStore.profileCacheStore.getString(key) ?: ""
    }

    protected fun cacheBoolean(key: String): Boolean {
        return DataStore.profileCacheStore.getBoolean(key, false)
    }
}
