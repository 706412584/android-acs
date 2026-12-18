/*
 *  This file is part of AndroidIDE-ACS.
 *
 *  AndroidIDE-ACS is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE-ACS is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE-ACS.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.quickbuild

import com.tom.rv2ide.activities.editor.QuickBuildClobberConfirmation
import com.tom.rv2ide.activities.editor.installTimeClobberConfirmation
import com.tom.rv2ide.activities.editor.quickBuildClobberConfirmation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class QuickBuildClobberConfirmationTest {

  @Test
  fun unknownApplicationIdConfirmsRatherThanInstallingBlind() = runBlocking {
    val decision =
        quickBuildClobberConfirmation(realApplicationId = null, needsConfirm = { true })
    assertEquals(QuickBuildClobberConfirmation.NeededForUnknownAppId, decision)
  }

  @Test
  fun knownApplicationIdAsksOnlyWhenTheSlotHoldsTheOtherBuild() = runBlocking {
    assertEquals(
        QuickBuildClobberConfirmation.NotNeeded,
        quickBuildClobberConfirmation("com.example.app") { false },
    )
    assertEquals(
        QuickBuildClobberConfirmation.Needed("com.example.app"),
        quickBuildClobberConfirmation("com.example.app") { true },
    )
  }

  @Test
  fun installTimeConfirmationDoesNotAskTwiceForTheSameTapAnswer() {
    val needed = QuickBuildClobberConfirmation.Needed("com.example.app")
    assertEquals(
        QuickBuildClobberConfirmation.NotNeeded,
        installTimeClobberConfirmation(atTap = needed, now = needed),
    )
    // A tap that confirmed an unknown occupant covers the same answer once the id resolves.
    assertEquals(
        QuickBuildClobberConfirmation.NotNeeded,
        installTimeClobberConfirmation(
            atTap = QuickBuildClobberConfirmation.NeededForUnknownAppId,
            now = needed,
        ),
    )
    // No tap answer: the install-time check stands.
    assertEquals(
        needed,
        installTimeClobberConfirmation(atTap = null, now = needed),
    )
  }
}
