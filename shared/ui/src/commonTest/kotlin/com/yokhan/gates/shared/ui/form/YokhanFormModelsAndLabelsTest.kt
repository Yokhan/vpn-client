package com.yokhan.gates.shared.ui.form

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class YokhanFormModelsAndLabelsTest {
    @Test
    fun russianFormLabelsAreDefaultsForChromeAndActions() {
        val labels = YokhanFormLabels.Russian
        assertEquals("ЗАГРУЗКА...", labels.loading)
        assertEquals("СОХРАНЕНИЕ...", labels.saving)
        assertEquals("СОХРАНИТЬ", YokhanFormAction.Save.label(labels))
        assertEquals("ПРИМЕНИТЬ", YokhanFormAction.Apply.label(labels))
        assertEquals("ОТМЕНА", YokhanFormAction.Cancel.label(labels))
        assertEquals("СБРОСИТЬ", YokhanFormAction.Reset.label(labels))
        assertEquals("ПОКАЗАТЬ", labels.showPassword)
        assertEquals("СКРЫТЬ", labels.hidePassword)
        assertEquals("Нет доступных вариантов", labels.emptyOptions)

        val actionField = YokhanFormField.Action(id = "open", label = "Настройка")
        assertEquals("ОТКРЫТЬ", actionField.actionLabel)
    }

    @Test
    fun hasBlockingValidationErrorsCatchesUntouchedBlankRequiredFields() {
        val blankRequiredText = formWithFields(
            YokhanFormField.Text(
                id = "server",
                label = "Сервер",
                value = "   ",
                required = true,
            ),
        )
        assertTrue(blankRequiredText.hasBlockingValidationErrors())

        val blankRequiredPassword = formWithFields(
            YokhanFormField.Password(
                id = "uuid",
                label = "UUID",
                value = "",
                required = true,
            ),
        )
        assertTrue(blankRequiredPassword.hasBlockingValidationErrors())

        val blankRequiredPort = formWithFields(
            YokhanFormField.Port(
                id = "port",
                label = "Порт",
                value = "",
            ),
        )
        assertTrue(blankRequiredPort.hasBlockingValidationErrors())

        val blankRequiredNumber = formWithFields(
            YokhanFormField.Number(
                id = "mtu",
                label = "MTU",
                value = "",
                required = true,
            ),
        )
        assertTrue(blankRequiredNumber.hasBlockingValidationErrors())

        val missingRequiredSelect = formWithFields(
            YokhanFormField.Select(
                id = "mode",
                label = "Режим",
                options = listOf(YokhanFormOption("auto", "Авто")),
                selectedOptionId = "",
                required = true,
            ),
        )
        assertTrue(missingRequiredSelect.hasBlockingValidationErrors())
    }

    @Test
    fun hasBlockingValidationErrorsIgnoresHiddenDisabledAndFilledRequiredFields() {
        val hiddenAndDisabledRequired = formWithFields(
            YokhanFormField.Text(
                id = "hidden",
                label = "Скрытое",
                value = "",
                required = true,
                visible = false,
            ),
            YokhanFormField.Text(
                id = "disabled",
                label = "Отключённое",
                value = "",
                required = true,
                enabled = false,
            ),
            YokhanFormField.Text(
                id = "filled",
                label = "Заполненное",
                value = "edge.example.net",
                required = true,
            ),
            YokhanFormField.Text(
                id = "optional",
                label = "Необязательное",
                value = "",
                required = false,
            ),
        )
        assertFalse(hiddenAndDisabledRequired.hasBlockingValidationErrors())
    }

    @Test
    fun hasBlockingValidationErrorsStillCatchesExplicitValidationError() {
        val explicitError = formWithFields(
            YokhanFormField.Port(
                id = "port",
                label = "Порт",
                value = "99999",
                validation = YokhanFormValidation(
                    state = YokhanFormValidationState.Error,
                    message = "Недопустимый порт",
                ),
            ),
        )
        assertTrue(explicitError.hasBlockingValidationErrors())
    }

    private fun formWithFields(vararg fields: YokhanFormField): YokhanFormState {
        return YokhanFormState(
            title = "Тест",
            dirty = true,
            sections = listOf(
                YokhanFormSection(
                    id = "main",
                    title = "ОСНОВНОЕ",
                    fields = fields.toList(),
                ),
            ),
        )
    }
}
