package com.kingzcheung.xime.ui.keyboard

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.data.PersonalKaomoji
import com.kingzcheung.xime.ui.theme.KeyShapes

@Composable
internal fun PersonalKaomojiPage(
    text: Color,
    accent: Color,
    pick: (String) -> Unit,
    feedback: (() -> Unit)?,
    onOpenInput: (() -> Unit)? = null,
    onRemoved: () -> Unit,
) {
    val context = LocalContext.current
    var faces by remember { mutableStateOf(PersonalKaomoji.get(context)) }
    var editingInline by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var lastRemoved by remember { mutableStateOf<Pair<Int, String>?>(null) }
    val cardShape = RoundedCornerShape(KeyShapes.current.radius(8.dp))
    val pillShape = RoundedCornerShape(20.dp)
    fun notice(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    fun triggerAdd() {
        feedback?.invoke()
        if (PersonalKaomoji.privateInput) {
            notice(PersonalKaomoji.RejectReason.PRIVATE_MODE.message)
            return
        }
        if (onOpenInput != null) {
            onOpenInput()
        } else {
            draft = ""
            errorText = null
            editingInline = true
        }
    }

    fun submitInlineDraft() {
        feedback?.invoke()
        when (val result = PersonalKaomoji.validate(context, draft)) {
            is PersonalKaomoji.ValidationResult.Valid -> {
                faces = PersonalKaomoji.add(context, result.face)
                draft = ""
                errorText = null
                editingInline = false
                lastRemoved = null
            }
            is PersonalKaomoji.ValidationResult.Invalid -> {
                errorText = result.message
            }
        }
    }

    Box(Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 4.dp)) {
        when {
            editingInline -> {
                val focusRequester = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
                Column(
                    Modifier.fillMaxSize().padding(horizontal = 8.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 42.dp)
                            .clip(cardShape)
                            .background(text.copy(alpha = 0.08f))
                            .border(
                                width = 1.dp,
                                color = if (errorText != null) Color(0xFFE57373) else accent.copy(alpha = 0.45f),
                                shape = cardShape,
                            )
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (draft.isEmpty()) {
                            Text(
                                "直接输入颜文字，如 ( ᗜ ˬ ᗜ )",
                                color = text.copy(alpha = 0.42f),
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = draft,
                            onValueChange = {
                                draft = it
                                if (errorText != null) errorText = null
                            },
                            singleLine = true,
                            textStyle = TextStyle(color = text, fontSize = 15.sp),
                            cursorBrush = SolidColor(accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { submitInlineDraft() }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester).testTag("kaomoji-input"),
                        )
                    }
                    val currentError = errorText
                    if (currentError != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            currentError,
                            color = Color(0xFFE57373),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("kaomoji-error"),
                        )
                    } else {
                        Spacer(Modifier.height(8.dp))
                    }
                    Row(
                        Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.height(34.dp)
                                .clip(pillShape)
                                .background(text.copy(alpha = 0.08f))
                                .testTag("kaomoji-cancel")
                                .clickable(role = Role.Button) {
                                    feedback?.invoke()
                                    editingInline = false
                                    errorText = null
                                }
                                .padding(horizontal = 18.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("取消", color = text.copy(alpha = 0.85f), fontSize = 13.sp)
                        }
                        Box(
                            Modifier.height(34.dp)
                                .clip(pillShape)
                                .background(accent.copy(alpha = 0.22f))
                                .border(1.dp, accent.copy(alpha = 0.4f), pillShape)
                                .testTag("kaomoji-confirm")
                                .clickable(role = Role.Button) { submitInlineDraft() }
                                .padding(horizontal = 20.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("添加", color = text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            faces.isEmpty() -> {
                Column(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "暂无自定义颜文字",
                        color = text.copy(alpha = 0.52f),
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.height(38.dp)
                            .clip(pillShape)
                            .background(accent.copy(alpha = 0.18f))
                            .border(1.dp, accent.copy(alpha = 0.36f), pillShape)
                            .testTag("kaomoji-add")
                            .clickable(role = Role.Button) { triggerAdd() }
                            .padding(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "添加颜文字", Modifier.size(17.dp), tint = text)
                        Spacer(Modifier.width(5.dp))
                        Text("添加颜文字", color = text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(128.dp),
                    modifier = Modifier.fillMaxSize()
                        .padding(bottom = if (lastRemoved != null) 34.dp else 0.dp)
                        .testTag("kaomoji-personal-grid"),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    item(key = "__add__") {
                        Row(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 40.dp)
                                .clip(cardShape)
                                .background(accent.copy(alpha = 0.15f))
                                .border(1.dp, accent.copy(alpha = 0.32f), cardShape)
                                .testTag("kaomoji-add")
                                .clickable(role = Role.Button) { triggerAdd() }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "添加颜文字", Modifier.size(17.dp), tint = text)
                            Spacer(Modifier.width(4.dp))
                            Text("添加", color = text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                    items(faces, key = { it }) { face ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(cardShape)
                                .background(text.copy(alpha = 0.08f))
                                .height(IntrinsicSize.Min),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.weight(1f)
                                    .heightIn(min = 40.dp)
                                    .fillMaxHeight()
                                    .testTag("kaomoji:$face")
                                    .clickable(role = Role.Button) { pick(face) }
                                    .padding(start = 8.dp, top = 4.dp, bottom = 4.dp, end = 2.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    face,
                                    color = text,
                                    fontSize = 15.sp,
                                    lineHeight = 20.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                )
                            }
                            Box(
                                Modifier.width(30.dp)
                                    .fillMaxHeight()
                                    .testTag("kaomoji-remove:$face")
                                    .clickable(role = Role.Button) {
                                        feedback?.invoke()
                                        val idx = faces.indexOf(face).coerceAtLeast(0)
                                        faces = PersonalKaomoji.remove(context, face)
                                        lastRemoved = idx to face
                                        onRemoved()
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "移除颜文字",
                                    modifier = Modifier.size(14.dp),
                                    tint = text.copy(alpha = 0.5f),
                                )
                            }
                        }
                    }
                }
            }
        }

        val removed = lastRemoved
        if (removed != null && !editingInline) {
            Row(
                Modifier.align(Alignment.BottomCenter)
                    .height(30.dp)
                    .clip(pillShape)
                    .background(text.copy(alpha = 0.12f))
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "已移除 ${removed.second}",
                    color = text.copy(alpha = 0.78f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 180.dp),
                )
                Text(
                    "撤销",
                    color = accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("kaomoji-undo").clickable(role = Role.Button) {
                        feedback?.invoke()
                        faces = PersonalKaomoji.add(context, removed.second)
                        lastRemoved = null
                    },
                )
            }
        }
    }
}
