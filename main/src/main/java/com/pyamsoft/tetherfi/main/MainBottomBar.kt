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

package com.pyamsoft.tetherfi.main

import androidx.annotation.CheckResult
import androidx.compose.animation.CapturedAnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.material3.FlexibleBottomAppBar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.pyamsoft.pydroid.theme.keylines
import com.pyamsoft.tetherfi.ui.surfaceAlpha

@Composable
@CheckResult
fun rememberAllDestinations(): List<MainView> {
  return remember { MainView.entries.toMutableStateList() }
}

@Composable
private fun MainNavigationBar(
    pagerState: PagerState,
    allDestinations: List<MainView>,
    onDestinationChanged: (MainView) -> Unit,
) {
  val currentPage = pagerState.currentPage
  for (index in allDestinations.indices) {
    val tab = allDestinations[index]
    val isSelected =
        remember(
            index,
            currentPage,
        ) {
          index == currentPage
        }

    MainDestination(
        destination = tab,
        isSelected = isSelected,
        onSelected = { onDestinationChanged(tab) },
    )
  }
}

@Composable
private fun MainDestination(
    modifier: Modifier = Modifier,
    destination: MainView,
    isSelected: Boolean,
    onSelected: () -> Unit,
) {
  val destinationName = stringResource(destination.displayNameRes)
  val tint = MaterialTheme.colorScheme.onPrimary.copy(alpha = surfaceAlpha(isSelected))

  Row(
      modifier =
          modifier
              .padding(
                  vertical = MaterialTheme.keylines.baseline,
                  horizontal = MaterialTheme.keylines.typography,
              )
              .clip(MaterialTheme.shapes.small)
              .clickable { onSelected() }
              .padding(all = MaterialTheme.keylines.typography),
      horizontalArrangement = Arrangement.Start,
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
        contentDescription = destinationName,
        painter = painterResource(destination.icon),
        tint = tint,
    )
    CapturedAnimatedVisibility(
        modifier = Modifier.padding(start = MaterialTheme.keylines.typography),
        visible = isSelected,
    ) {
      Text(
          text = destinationName,
          style = MaterialTheme.typography.labelSmall,
          color = tint,
          maxLines = 1,
          softWrap = false,
      )
    }
  }
}

@Composable
fun MainBottomBar(
    modifier: Modifier = Modifier,
    pagerState: PagerState,
    allDestinations: List<MainView>,
    onDestinationChanged: (MainView) -> Unit,
) {
  Column(
      modifier = modifier,
  ) {
    FlexibleBottomAppBar(
        modifier =
            modifier.clip(
                MaterialTheme.shapes.large.copy(
                    bottomEnd = ZeroCornerSize,
                    bottomStart = ZeroCornerSize,
                ),
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        containerColor = MaterialTheme.colorScheme.primary,
    ) {
      MainNavigationBar(
          pagerState = pagerState,
          allDestinations = allDestinations,
          onDestinationChanged = onDestinationChanged,
      )
    }
  }
}

@Preview
@Composable
private fun PreviewMainBottomBar() {
  val allDestinations = rememberAllDestinations()
  MainBottomBar(
      pagerState =
          rememberPagerState(
              initialPage = 0,
              initialPageOffsetFraction = 0F,
              pageCount = { allDestinations.size },
          ),
      allDestinations = allDestinations,
      onDestinationChanged = {},
  )
}
