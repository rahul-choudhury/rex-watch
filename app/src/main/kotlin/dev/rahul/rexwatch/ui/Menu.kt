@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.rahul.rexwatch.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource

class MenuAction(val label: String, @param:DrawableRes val icon: Int, val enabled: Boolean = true, val onClick: () -> Unit)

/** Material's vertical menu: each group is its own rounded block, with a small gap between them. */
@Composable
fun GroupedMenu(open: Boolean, onDismiss: () -> Unit, vararg groups: List<MenuAction>) {
    DropdownMenuPopup(open, onDismiss) {
        groups.forEachIndexed { g, actions ->
            if (g > 0) Spacer(Modifier.height(MenuDefaults.GroupSpacing))
            DropdownMenuGroup(MenuDefaults.groupShape(g, groups.size)) {
                actions.forEachIndexed { i, a ->
                    DropdownMenuItem(
                        onClick = { onDismiss(); a.onClick() }, text = { Text(a.label) },
                        shape = MenuDefaults.itemShape(i, actions.size).shape, enabled = a.enabled,
                        leadingIcon = { Icon(painterResource(a.icon), null, Modifier.size(MenuDefaults.LeadingIconSize)) },
                    )
                }
            }
        }
    }
}

/** Names an icon button when it's held or hovered over, for an icon that may not say it all. */
@Composable
fun Tip(text: String, content: @Composable () -> Unit) = TooltipBox(
    TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below), { PlainTooltip { Text(text) } }, rememberTooltipState(), content = content,
)
