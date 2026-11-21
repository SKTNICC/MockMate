package com.mockmate.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.mockmate.app.ui.AppState
import com.mockmate.app.ui.AppViewModel
import com.mockmate.app.ui.components.BrandMark
import com.mockmate.app.ui.components.InfoCard
import com.mockmate.app.ui.components.PorcelainTextField
import com.mockmate.app.ui.components.PorcelainTopBar
import com.mockmate.app.ui.components.PrimaryAction

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthScreen(vm: AppViewModel, state: AppState) {
    var registerMode by rememberSaveable { mutableStateOf(false) }
    var username by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var showNote by rememberSaveable { mutableStateOf(false) }

    Scaffold(topBar = { PorcelainTopBar(title = { Text("面搭") }) }) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text("模拟面试", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            "核对简历和岗位要求，制定计划，再用语音或文字练习。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    BrandMark(Modifier.size(84.dp))
                }
            }
            item {
                InfoCard(title = if (registerMode) "注册新账号" else "登录") {
                    PorcelainTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("用户名（3–32 位字母、数字或下划线）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    )
                    Spacer(Modifier.height(8.dp))
                    PorcelainTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("密码（10–128 字符）") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(12.dp))
                    PrimaryAction(
                        text = if (registerMode) "注册并登录" else "登录",
                        onClick = { vm.authenticate(registerMode, username, password) },
                        enabled = !state.loading,
                    )
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = { registerMode = !registerMode }) {
                        Text(if (registerMode) "已有账号？去登录" else "没有账号？注册")
                    }
                }
            }
            item {
                TextButton(onClick = { showNote = true }) { Text("数据与授权说明") }
                Spacer(Modifier.height(12.dp))
            }
        }
        if (showNote) {
            DataAuthorizationDialog(onDismiss = { showNote = false })
        }
    }
}
