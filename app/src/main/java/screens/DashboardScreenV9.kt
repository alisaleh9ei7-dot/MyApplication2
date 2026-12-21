package com.example.myapplication.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun DashboardScreenV9(onNavigate: (String) -> Unit) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("الرئيسية", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("اختر العملية التي تريد تنفيذها.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = { onNavigate("sales") }, modifier = Modifier.fillMaxWidth()) { Text("بيع جديد") }
        Button(onClick = { onNavigate("purchases") }, modifier = Modifier.fillMaxWidth()) { Text("شراء جديد") }
        Button(onClick = { onNavigate("inventory") }, modifier = Modifier.fillMaxWidth()) { Text("المخزون") }
        Button(onClick = { onNavigate("items") }, modifier = Modifier.fillMaxWidth()) { Text("الأصناف") }
        Button(onClick = { onNavigate("suppliers") }, modifier = Modifier.fillMaxWidth()) { Text("الموردون") }
        Button(onClick = { onNavigate("reports") }, modifier = Modifier.fillMaxWidth()) { Text("التقارير الثلاثة") }
    }
}
