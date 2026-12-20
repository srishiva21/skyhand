package io.opensky.android.ui

import androidx.lifecycle.ViewModel

/**
 * Preserves active tab and UI expansion state across screen rotations and configuration changes.
 */
class MainViewModel : ViewModel() {
    var activeTab: Int = 0
    var advancedExpanded: Boolean = false
}
