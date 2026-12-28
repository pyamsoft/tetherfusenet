/*
 * Copyright 2026 pyamsoft
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at:
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.pyamsoft.tetherfi.status.sections.broadcast

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.pyamsoft.pydroid.theme.keylines
import com.pyamsoft.pydroid.ui.haptics.LocalHapticManager
import com.pyamsoft.tetherfi.ui.textAlpha

@Composable
internal inline fun <reified T : Any> BroadcastSelection(
    modifier: Modifier = Modifier,
    isEditable: Boolean,
    currentSelection: T?,
    allSelections: Collection<T>,
    @StringRes title: Int,
    crossinline onSelect: (T) -> Unit,
    crossinline onResolveStrings: (T) -> Strings,
) {
  BroadcastSelection(
      modifier = modifier,
      isEditable = isEditable,
      currentSelection = currentSelection,
      allSelections = remember(allSelections) { allSelections.toTypedArray() },
      title = title,
      onSelect = { onSelect(it) },
      onResolveStrings = { onResolveStrings(it) },
  )
}

@Composable
internal fun <T : Any> BroadcastSelection(
    modifier: Modifier = Modifier,
    isEditable: Boolean,
    currentSelection: T?,
    allSelections: Array<T>,
    @StringRes title: Int,
    onSelect: (T) -> Unit,
    onResolveStrings: (T) -> Strings,
) {
  Column(
      modifier = modifier,
  ) {
    Text(
        modifier = Modifier.padding(horizontal = MaterialTheme.keylines.content),
        text = stringResource(title),
        style =
            MaterialTheme.typography.headlineSmall.copy(
                fontWeight = FontWeight.W700,
                color =
                    MaterialTheme.colorScheme.primary.copy(
                        alpha = textAlpha(isEditable),
                    ),
            ),
    )

    val hapticManager = LocalHapticManager.current
    val handleResolveStrings by rememberUpdatedState(onResolveStrings)

    Row(
        modifier =
            Modifier.fillMaxWidth()
                .padding(horizontal = MaterialTheme.keylines.content)
                .padding(top = MaterialTheme.keylines.content),
        horizontalArrangement = ButtonGroupDefaults.HorizontalArrangement,
    ) {
      allSelections.forEachIndexed { index, selection ->
        val isSelected = remember(selection, currentSelection) { selection == currentSelection }

        val strings = remember(selection) { handleResolveStrings(selection) }

        ToggleButton(
            modifier = Modifier.weight(1F),
            enabled = isEditable,
            checked = isSelected,
            onCheckedChange = { checked ->
              if (checked) {
                hapticManager?.toggleOn()
                onSelect(selection)
              }
            },
            shapes =
                when (index) {
                  0 ->
                      ButtonGroupDefaults.connectedLeadingButtonShapes(
                          checkedShape = ButtonGroupDefaults.connectedLeadingButtonShape,
                      )

                  allSelections.lastIndex ->
                      ButtonGroupDefaults.connectedTrailingButtonShapes(
                          checkedShape = ButtonGroupDefaults.connectedTrailingButtonShape,
                      )

                  else ->
                      ButtonGroupDefaults.connectedMiddleButtonShapes(
                          checkedShape = MaterialTheme.shapes.small,
                      )
                },
        ) {
          Text(
              text = stringResource(strings.title),
              style = MaterialTheme.typography.labelLarge,
          )
        }
      }
    }

    if (currentSelection != null) {
      val strings = remember(currentSelection) { handleResolveStrings(currentSelection) }
      Text(
          modifier =
              Modifier.padding(horizontal = MaterialTheme.keylines.content)
                  .padding(top = MaterialTheme.keylines.content),
          text = stringResource(strings.description),
          style =
              MaterialTheme.typography.bodyMedium.copy(
                  color =
                      MaterialTheme.colorScheme.onSurfaceVariant.copy(
                          alpha = textAlpha(isEditable),
                      ),
              ),
      )
    }
  }
}
