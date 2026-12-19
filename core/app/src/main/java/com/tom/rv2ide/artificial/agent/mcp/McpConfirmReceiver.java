/*
 * This file is part of AndroidCodeStudio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.agent.mcp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 接收确认通知里「允许 / 拒绝」按钮的广播（由 {@link McpConfirmPrompt} 发出）。
 *
 * <p>manifest 中 {@code exported=false}：广播只能由本应用创建的 PendingIntent 触发。
 */
public final class McpConfirmReceiver extends BroadcastReceiver {

  public static final String ACTION = "com.tom.rv2ide.artificial.agent.mcp.CONFIRM";
  public static final String EXTRA_ID = "prompt_id";
  public static final String EXTRA_ALLOW = "allow";

  @Override
  public void onReceive(Context context, Intent intent) {
    if (intent == null || !ACTION.equals(intent.getAction())) {
      return;
    }
    int id = intent.getIntExtra(EXTRA_ID, -1);
    boolean allow = intent.getBooleanExtra(EXTRA_ALLOW, false);
    McpConfirmPrompt.resolve(id, allow);
  }
}
