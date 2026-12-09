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

package com.pyamsoft.tetherfi.server.proxy.session.netty.handler.channel

/**
 * Tethered clients are only reachable on the device's default routing, while upstream traffic must
 * leave on the user's preferred network, so a UDP association needs one socket for each side.
 */
@ConsistentCopyVisibility
internal data class UdpChannelCreators
internal constructor(
    val client: ChannelCreator,
    val upstream: ChannelCreator,
)
