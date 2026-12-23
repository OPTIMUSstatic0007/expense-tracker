package com.aditya.houseledger.testing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executor
import javax.swing.SwingUtilities

/**
 * The thread Compose draws on, for `Dispatchers.setMain`. A phone runs view models there too. With a background
 * dispatcher instead, state changes while the screen is being measured, and a list can keep its old rows for good.
 */
val ScreenThread: CoroutineDispatcher = Executor { SwingUtilities.invokeLater(it) }.asCoroutineDispatcher()
