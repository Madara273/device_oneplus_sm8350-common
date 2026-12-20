// SPDX-License-Identifier: Apache-2.0

package com.matrixx.diagnostics.data

import java.io.File

internal fun readKernelText(file: File): String? =
    runCatching { file.readText().trim().takeIf { it.isNotEmpty() } }.getOrNull()
