package ru.topacademy.omni.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.topacademy.omni.domain.model.Lesson
import ru.topacademy.omni.domain.model.LessonJournal
import ru.topacademy.omni.domain.model.LessonStatus
import ru.topacademy.omni.domain.model.StudentJournalEntry
import ru.topacademy.omni.ui.theme.ActiveGreen
import ru.topacademy.omni.ui.theme.ActiveGreenBg
import ru.topacademy.omni.ui.theme.AmberPrimary
import ru.topacademy.omni.ui.theme.BlueAccent

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LessonDetailSheet(
    lesson: Lesson,
    status: LessonStatus,
    journal: LessonJournal? = null,
    isJournalLoading: Boolean = false,
    isJournalSaving: Boolean = false,
    journalError: String? = null,
    canCopyFromPrev: Boolean = false,
    onSaveTheme: (String) -> Unit = {},
    onSelectGroup: (String) -> Unit = {},
    onSetAttendance: (String, Int) -> Unit = { _, _ -> },
    onMarkAllPresent: () -> Unit = {},
    onCopyFromPrev: () -> Unit = {},
    onSetMark: (String, Int, String) -> Unit = { _, _, _ -> },
    onSetAllMaxMark: (Int, String) -> Unit = { _, _ -> },
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colorScheme = MaterialTheme.colorScheme

    var themeInput by remember(lesson.id, journal?.curGroup) { mutableStateOf(journal?.theme ?: "") }
    var selectedMarkType by remember(lesson.id) { mutableIntStateOf(4) } // 4 = Работа на паре, 2 = Контрольная
    val isEditableToday = remember(lesson.id, lesson.date, lesson.branchName) {
        val zone = ru.topacademy.omni.domain.util.BranchTimeZoneResolver.resolveZoneId(lesson.branchName)
        val todayIso = java.time.Instant.now().atZone(zone).toLocalDate()
            .format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE)
        lesson.date == todayIso
    }

    LaunchedEffect(journal?.curGroup, journal?.theme) {
        if (journal != null) {
            themeInput = journal.theme
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            // Header row with Lenta Num & Status
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Пара №${lesson.lentaNum}",
                    color = colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )

                when (status) {
                    LessonStatus.LIVE_ACTIVE -> {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(ActiveGreenBg)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(ActiveGreen)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "ИДЁТ СЕЙЧАС",
                                color = ActiveGreen,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    LessonStatus.NEXT_UPCOMING -> {
                        Text(
                            text = "СЛЕДУЮЩАЯ",
                            color = AmberPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    else -> {
                        Text(
                            text = "${lesson.startTime} – ${lesson.endTime}",
                            color = colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = lesson.subject.ifEmpty { "Занятие" },
                color = colorScheme.onSurface,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 24.sp
            )

            Spacer(modifier = Modifier.height(12.dp))

            DetailRow(label = "Время", value = "${lesson.startTime} – ${lesson.endTime}")
            if (lesson.group.isNotEmpty()) {
                DetailRow(label = "Группа", value = lesson.group)
            }
            DetailRow(label = "Аудитория", value = lesson.room)
            DetailRow(label = "Филиал", value = lesson.branchName)
            DetailRow(label = "Дата", value = lesson.date)

            val attendanceLabel = if (lesson.isAttendanceMarked) "Отмечена в журнале" else "Не отмечена"
            val attendanceColor = if (lesson.isAttendanceMarked) Color(0xFF16A34A) else Color(0xFFD97706)
            DetailRow(label = "Посещаемость", value = attendanceLabel, valueColor = attendanceColor)

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.4f))
            Spacer(modifier = Modifier.height(12.dp))

            // Live Journal Section (in-memory only)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Отметка пары и журнал",
                    color = colorScheme.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                if (isJournalLoading || isJournalSaving) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                }
            }

            Text(
                text = if (isEditableToday) {
                    "Данные студентов не сохраняются на устройстве"
                } else {
                    "Только просмотр: редактирование доступно только за текущий день"
                },
                color = if (isEditableToday) colorScheme.onSurfaceVariant else AmberPrimary,
                fontSize = 11.sp
            )

            if (!journalError.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = journalError,
                    color = colorScheme.error,
                    fontSize = 12.sp
                )
            }

            if (journal != null) {
                if (journal.groups.size > 1) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        journal.groups.forEach { grp ->
                            FilterChipButton(
                                text = grp.name,
                                selected = grp.id == journal.curGroup,
                                onClick = {
                                    if (!isJournalLoading && !isJournalSaving && grp.id != journal.curGroup) {
                                        onSelectGroup(grp.id)
                                    }
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = themeInput,
                    onValueChange = { themeInput = it },
                    label = { Text("Тема занятия", fontSize = 12.sp) },
                    singleLine = true,
                    readOnly = !isEditableToday || !journal.canSetTheme,
                    enabled = !isJournalSaving,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                )

                if (isEditableToday) {
                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { onSaveTheme(themeInput) },
                            enabled = !isJournalSaving && themeInput.isNotBlank() && journal.canSetTheme,
                            modifier = Modifier.weight(1f).height(40.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = BlueAccent),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Сохранить тему", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }

                        if (journal.students.isNotEmpty()) {
                            OutlinedButton(
                                onClick = onMarkAllPresent,
                                enabled = !isJournalSaving,
                                modifier = Modifier.height(40.dp),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("Все были", fontSize = 12.sp)
                            }
                        }
                    }

                    if (canCopyFromPrev) {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onCopyFromPrev,
                            enabled = !isJournalSaving,
                            modifier = Modifier.fillMaxWidth().height(38.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Скопировать с прошлой пары", fontSize = 12.sp)
                        }
                    }
                }

                if (journal.students.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(14.dp))

                    val gradeOptions = if (journal.allowedMarks.isNotEmpty()) {
                        journal.allowedMarks.filter { it != "-" } + "-"
                    } else if (lesson.branchCategory == "COLLEGE" || lesson.branchCategory == "SCHOOL") {
                        listOf("1", "2", "3", "4", "5", "-")
                    } else {
                        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "-")
                    }
                    val maxMark = gradeOptions.filter { it != "-" }.maxByOrNull { it.toIntOrNull() ?: 0 }

                    // Grade type selector: 4 (Работа на паре) / 2 (Контрольная) + max mark all button
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Оценка:",
                                fontSize = 12.sp,
                                color = colorScheme.onSurfaceVariant
                            )
                            FilterChipButton(
                                text = "На паре",
                                selected = selectedMarkType == 4,
                                onClick = { selectedMarkType = 4 }
                            )
                            FilterChipButton(
                                text = "Контрольная",
                                selected = selectedMarkType == 2,
                                onClick = { selectedMarkType = 2 }
                            )
                        }

                        if (isEditableToday && maxMark != null) {
                            FilterChipButton(
                                text = "Всем $maxMark",
                                selected = false,
                                onClick = {
                                    if (!isJournalSaving) {
                                        onSetAllMaxMark(selectedMarkType, maxMark)
                                    }
                                }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        journal.students.forEach { student ->
                            StudentJournalRow(
                                student = student,
                                markType = selectedMarkType,
                                gradeOptions = gradeOptions,
                                enabled = isEditableToday && !isJournalSaving,
                                onSetAttendance = { was -> onSetAttendance(student.idStud, was) },
                                onSetMark = { mark -> onSetMark(student.idStud, selectedMarkType, mark) }
                            )
                        }
                    }
                } else {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Список студентов для этой пары пуст.",
                        color = colorScheme.onSurfaceVariant,
                        fontSize = 12.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@Composable
private fun FilterChipButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Text(
        text = text,
        fontSize = 11.5.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        color = if (selected) Color.White else colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) BlueAccent else colorScheme.surfaceVariant)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp)
    )
}

@Composable
private fun StudentJournalRow(
    student: StudentJournalEntry,
    markType: Int,
    gradeOptions: List<String>,
    enabled: Boolean,
    onSetAttendance: (Int) -> Unit,
    onSetMark: (String) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val currentMark = if (markType == 2) student.mark2 else student.mark4
    val canGrade = enabled && student.idVizit > 0L && student.was != 0

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colorScheme.surfaceVariant)
            .border(1.dp, colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .padding(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = student.fullName,
                color = colorScheme.onSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                AttendanceButton("Б", selected = student.was == 1, activeColor = Color(0xFF16A34A), enabled = enabled) {
                    onSetAttendance(1)
                }
                AttendanceButton("О", selected = student.was == 2, activeColor = Color(0xFFD97706), enabled = enabled) {
                    onSetAttendance(2)
                }
                AttendanceButton("Н", selected = student.was == 0, activeColor = Color(0xFFDC2626), enabled = enabled) {
                    onSetAttendance(0)
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        val rows = gradeOptions.chunked(7)
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            rows.forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    rowItems.forEach { value ->
                        val isSelected = (value != "-" && currentMark == value) || (value == "-" && currentMark.isEmpty())
                        val displayText = if (value == "-") "—" else value
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(28.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(
                                    when {
                                        !canGrade -> colorScheme.surface.copy(alpha = 0.4f)
                                        isSelected && value != "-" -> BlueAccent
                                        else -> colorScheme.surface
                                    }
                                )
                                .border(
                                    1.dp,
                                    if (isSelected && value != "-") BlueAccent else colorScheme.outline.copy(alpha = 0.5f),
                                    RoundedCornerShape(7.dp)
                                )
                                .clickable(enabled = canGrade) { onSetMark(value) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = displayText,
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = when {
                                    !canGrade -> colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                    isSelected && value != "-" -> Color.White
                                    else -> colorScheme.onSurface
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AttendanceButton(
    label: String,
    selected: Boolean,
    activeColor: Color,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(width = 30.dp, height = 26.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (selected) activeColor else colorScheme.surface)
            .border(1.dp, if (selected) activeColor else colorScheme.outline, RoundedCornerShape(7.dp))
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            color = if (selected) Color.White else colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = colorScheme.onSurfaceVariant,
            fontSize = 13.sp
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
