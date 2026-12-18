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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.material3.FlexibleBottomAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.tooling.preview.Preview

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
