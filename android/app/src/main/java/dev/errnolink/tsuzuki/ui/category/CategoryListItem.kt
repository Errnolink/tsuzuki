package dev.errnolink.tsuzuki.ui.category

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.Check
import dev.errnolink.tsuzuki.designsystem.ContextMenuAction
import dev.errnolink.tsuzuki.designsystem.Ellipsis
import dev.errnolink.tsuzuki.designsystem.GlassMenu
import dev.errnolink.tsuzuki.designsystem.IconButton
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.designsystem.PlainIconButton
import dev.errnolink.tsuzuki.designsystem.Plus
import dev.errnolink.tsuzuki.designsystem.SegmentGap
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcon
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.categoryIcon
import dev.errnolink.tsuzuki.designsystem.groupRowShape
import sh.calvin.reorderable.ReorderableCollectionItemScope
import tachiyomi.domain.category.model.Category
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun ReorderableCollectionItemScope.CategoryListItem(
    category: Category,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onHide: () -> Unit,
    onIconClick: () -> Unit,
    /** Titles in it. Null until they are counted. */
    titles: Int?,
    pickingIcon: Boolean,
    /** Gets this row's place in the window. */
    picker: @Composable (row: () -> Rect?) -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = groupRowShape(first = true, last = true),
    divider: Boolean = false,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
) {
    var showActions by remember { mutableStateOf(false) }
    val colors = TsuzukiTheme.colors
    val moveUp = stringResource(MR.strings.tsuzuki_move_up)
    val moveDown = stringResource(MR.strings.tsuzuki_move_down)
    val iconLabel = stringResource(MR.strings.tsuzuki_category_icon_of, category.name)
    val cut = with(LocalDensity.current) { if (divider) SegmentGap.toPx() else 0f }
    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val count = titles?.let { pluralStringResource(MR.plurals.tsuzuki_num_titles, it, it) }
    Row(
        modifier.fillMaxWidth()
            .onPlaced { place = it }
            .clip(shape).background(colors.grouped)
            .then(
                // Twice as wide as it shows, because the shape cuts the outer half. A border would follow the whole row and
                // not the shape, which ends before the cut to the next row.
                if (pickingIcon) Modifier.drawWithContent { drawContent(); drawOutline(shape.createOutline(size, layoutDirection, this), colors.accent, style = Stroke(4.dp.toPx())) } else Modifier,
            )
            // The row itself is the handle: a tap renames, a long press lifts it.
            .longPressDraggableHandle()
            .clickable(onClick = onRename)
            .semantics {
                customActions = buildList {
                    onMoveUp?.let { up -> add(CustomAccessibilityAction(moveUp) { up(); true }) }
                    onMoveDown?.let { down -> add(CustomAccessibilityAction(moveDown) { down(); true }) }
                }
            }
            .categoryRowPadding(last = !divider),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            CategoryIconCircle(
                categoryIcon(category.icon),
                Modifier
                    .clickable(role = Role.Button, onClick = onIconClick)
                    .semantics { contentDescription = iconLabel },
            )
            picker { place?.takeIf { it.isAttached }?.let { Rect(it.positionInWindow(), Size(it.size.width.toFloat(), it.size.height - cut)) } }
        }
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            TsuzukiText(category.name, color = if (category.hidden) colors.secondary else colors.text)
            if (category.hidden) {
                TsuzukiText("Hidden", style = TsuzukiTheme.typography.caption1, color = colors.secondary)
            }
        }
        if (count != null) {
            TsuzukiText("$titles", Modifier.semantics { contentDescription = count }, color = colors.secondary, maxLines = 1)
        }
        Box {
            PlainIconButton("Category actions", { showActions = true }) { Icon(TsuzukiIcons.Ellipsis, null, tint = colors.text) }
            GlassMenu(
                showActions,
                category.name,
                listOfNotNull(
                    ContextMenuAction(stringResource(MR.strings.action_rename_category), icon = { Icon(MenuSymbols.Edit, null, tint = colors.text) }, onClick = onRename),
                    onMoveUp?.let { ContextMenuAction(moveUp, icon = { Icon(MenuSymbols.ArrowUp, null, tint = colors.text) }, onClick = it) },
                    onMoveDown?.let { ContextMenuAction(moveDown, icon = { Icon(MaterialSymbols.ArrowDown, null, tint = colors.text) }, onClick = it) },
                    ContextMenuAction(if (category.hidden) "Show category" else "Hide category", icon = { Icon(MenuSymbols.EyeOff, null, tint = colors.text) }, onClick = onHide),
                    ContextMenuAction(stringResource(MR.strings.delete_category), icon = { Icon(MenuSymbols.Delete, null, tint = colors.destructive) }, destructive = true, onClick = onDelete),
                ),
                onDismissRequest = { showActions = false },
            )
        }
    }
}

/** 64 dp of row around its circle. A segment of a group ends before its cut, so its words stand in the middle without it. */
@Composable
private fun Modifier.categoryRowPadding(last: Boolean): Modifier =
    padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp + if (!last) SegmentGap else 0.dp)
        .heightIn(min = 48.dp)


/** The tonal circle at the start of a row. [modifier] goes inside its shape. */
@Composable
private fun CategoryIconCircle(icon: ImageVector, modifier: Modifier = Modifier) {
    val colors = TsuzukiTheme.colors
    Box(
        // Drawn at 44 dp, touched at 48.
        Modifier.minimumInteractiveComponentSize().size(44.dp).clip(CircleShape).background(colors.text.copy(alpha = 0.08f)).then(modifier),
        contentAlignment = Alignment.Center,
    ) {
        TsuzukiIcon(icon, null, Modifier.size(24.dp), tint = colors.accent)
    }
}

internal fun isValidNewCategoryName(draft: String, existingNames: List<String>): Boolean {
    val trimmed = draft.trim()
    return trimmed.isNotEmpty() && existingNames.none { it.trim().equals(trimmed, ignoreCase = true) }
}

@Composable
fun CategoryInlineAddRow(
    existingNames: List<String>,
    onCreate: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "New category",
    shape: Shape = groupRowShape(first = true, last = true),
    /** A plus in a circle before the name, in line with the icons of the rows above; the button comes with the first letter. */
    plus: Boolean = false,
) {
    val colors = TsuzukiTheme.colors
    var draft by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    val focusRequester = remember { FocusRequester() }
    val valid = isValidNewCategoryName(draft.text, existingNames)
    val confirm: () -> Unit = {
        if (valid) {
            onCreate(draft.text.trim())
            draft = TextFieldValue("")
            focusRequester.requestFocus()
        }
    }
    Row(
        modifier.fillMaxWidth().clip(shape).background(colors.grouped)
            .then(if (plus) Modifier.categoryRowPadding(last = true) else Modifier.padding(horizontal = 8.dp, vertical = 8.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (plus) CategoryIconCircle(TsuzukiIcons.Plus, Modifier.clickable { focusRequester.requestFocus() }.clearAndSetSemantics { })
        BasicTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.weight(1f)
                .focusRequester(focusRequester)
                .padding(start = if (plus) 14.dp else 8.dp, end = 8.dp)
                .semantics { contentDescription = placeholder },
            textStyle = TsuzukiTheme.typography.body.copy(color = colors.text),
            cursorBrush = SolidColor(colors.accent),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { confirm() }),
            decorationBox = { inner ->
                Box(Modifier.padding(vertical = 12.dp)) {
                    if (draft.text.isEmpty()) TsuzukiText(placeholder, color = colors.secondary, maxLines = 1)
                    inner()
                }
            },
        )
        if (!plus || draft.text.isNotEmpty()) IconButton("Add category", confirm, enabled = valid) {
            Icon(TsuzukiIcons.Check, null, Modifier.size(20.dp), tint = if (valid) colors.accent else colors.secondary)
        }
    }
}
