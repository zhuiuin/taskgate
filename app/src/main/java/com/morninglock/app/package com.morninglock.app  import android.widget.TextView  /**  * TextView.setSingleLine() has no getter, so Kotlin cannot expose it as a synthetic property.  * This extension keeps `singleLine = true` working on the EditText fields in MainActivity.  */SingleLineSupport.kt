package com.morninglock.app

import android.widget.TextView

/**
 * TextView.setSingleLine() has no getter, so Kotlin cannot expose it as a synthetic property.
 * This extension keeps `singleLine = true` working on the EditText fields in MainActivity.
 */
var TextView.singleLine: Boolean
    get() = false
    set(value) { setSingleLine(value) }
