package com.openvibes.printify.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvibes.printify.ApiException
import com.openvibes.printify.AppModel
import kotlinx.coroutines.launch

private const val DOCS = "https://github.com/OpenVibes/printify#set-up-a-server"

@Composable
private fun SetupPage(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 28.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Spacer(Modifier.height(48.dp))
            Logo(60)
            Spacer(Modifier.height(18.dp))
            Text("Printify", fontSize = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
            content()
            Spacer(Modifier.height(40.dp))
        }
    }
}

/** First run: print on this phone's printers, or through a Printify server. */
@Composable
fun SetupScreen(model: AppModel, modifier: Modifier = Modifier) {
    var serverForm by remember { mutableStateOf(model.setupServerForm) }
    if (serverForm) {
        BackHandler { serverForm = false; model.setupServerForm = false }
        ServerForm(model, modifier) { serverForm = false; model.setupServerForm = false }
        return
    }
    SetupPage(modifier) {
        Text("Edit photos and PDFs, merge them, draw, and print. How do you want to print?", color = P.Muted, fontSize = 15.sp)
        Spacer(Modifier.height(24.dp))
        Choice(Icons.Outlined.PhoneAndroid, "This phone's printers",
            "Print to a Wi-Fi or network printer through Android's print dialog. Files stay on this phone. No server, no account.") {
            model.useDevice()
        }
        Spacer(Modifier.height(12.dp))
        Choice(Icons.Outlined.Dns, "A Printify server",
            "A computer with the printer plugged in runs Printify. Print from anywhere that can reach it, queue jobs while the printer is off, and let AI assistants print.") {
            serverForm = true
        }
        Spacer(Modifier.height(16.dp))
        Hint("You can change this later in Settings.")
    }
}

@Composable
private fun Choice(icon: ImageVector, title: String, text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(P.Surface).border(1.dp, P.Line, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick).padding(18.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(P.AccentSoft), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = P.Accent)
        }
        HSpace(14)
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            Spacer(Modifier.height(2.dp))
            Text(text, color = P.Muted, fontSize = 14.sp, lineHeight = 19.sp)
        }
    }
}

@Composable
private fun ServerForm(model: AppModel, modifier: Modifier, onBack: () -> Unit) {
    var server by remember { mutableStateOf(model.server) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val uri = androidx.compose.ui.platform.LocalUriHandler.current

    fun go() {
        if (busy || server.isBlank()) return
        busy = true
        error = null
        scope.launch {
            try {
                // No sign-in: straight in. Otherwise the sign-in screen opens (mode stays unset until then).
                val cfg = model.connect(server)
                if (cfg != null) model.needSignIn(cfg)
            } catch (e: ApiException) {
                error = e.message
            } finally { busy = false }
        }
    }

    SetupPage(modifier) {
        Text("Connect to your Printify server.", color = P.Muted, fontSize = 15.sp)
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            server, { server = it; error = null }, label = { Text("Server address") }, singleLine = true,
            placeholder = { Text("http://192.168.1.20:8810") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { go() }),
        )
        Hint("The address of the computer running the Printify server, with its port (8810 unless you changed it). " +
            "This phone has to reach it, on the same network or over a VPN.", Modifier.padding(top = 6.dp))
        error?.let { Spacer(Modifier.height(10.dp)); Text(it, color = Color(0xFFC0392B), fontSize = 14.sp) }
        Spacer(Modifier.height(20.dp))
        Button(::go, enabled = !busy && server.isNotBlank(), modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(14.dp)) {
            Text(if (busy) "Connecting…" else "Connect", fontSize = 16.sp)
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onBack) { Text("Back", color = P.Ink) }
            TextButton({ uri.openUri(DOCS) }) { Text("How to set up a server", color = P.Accent) }
        }
    }
}

/** Sign in or create an account on a server with accounts. */
@Composable
fun LoginScreen(model: AppModel, modifier: Modifier = Modifier) {
    val cfg = model.loginConfig
    var register by remember(cfg) { mutableStateOf(cfg?.optBoolean("has_users") == false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var showPw by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val hasUsers = cfg?.optBoolean("has_users", true) ?: true
    val canRegister = cfg?.optBoolean("registration_open", true) ?: true

    // Opened straight from a saved server whose sign-in ended: ask it how it signs in.
    LaunchedEffect(model.server) {
        if (cfg == null) try {
            val c = model.connect(model.server)
            if (c != null) model.needSignIn(c)
        } catch (_: ApiException) {}
    }

    fun submit() {
        if (busy) return
        error = null
        busy = true
        scope.launch {
            try { model.signIn(email, password, register, name) } catch (e: ApiException) { error = e.message } finally { busy = false }
        }
    }

    SetupPage(modifier) {
        Text(if (!hasUsers) "Create the first account. It becomes the admin of this server." else "Sign in to your Printify server.",
            color = P.Muted, fontSize = 15.sp)
        Spacer(Modifier.height(24.dp))
        if (register) {
            Field(name, { name = it }, "Your name")
            Spacer(Modifier.height(12.dp))
        }
        Field(email, { email = it }, "Email", keyboard = KeyboardType.Email)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            password, { password = it }, label = { Text("Password") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
            visualTransformation = if (showPw) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            trailingIcon = {
                IconButton({ showPw = !showPw }) {
                    Icon(if (showPw) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (showPw) "Hide password" else "Show password")
                }
            },
            supportingText = if (register) ({ Text("At least 8 characters") }) else null,
        )
        error?.let { Spacer(Modifier.height(10.dp)); Text(it, color = Color(0xFFC0392B), fontSize = 14.sp) }
        Spacer(Modifier.height(20.dp))
        Button(
            ::submit, enabled = !busy && email.isNotBlank() && password.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(14.dp),
        ) { Text(if (busy) "Please wait…" else if (register) "Create account" else "Sign in", fontSize = 16.sp) }
        if (hasUsers && (register || canRegister)) {
            TextButton({ register = !register; error = null }, Modifier.align(Alignment.CenterHorizontally)) {
                Text(if (register) "I already have an account" else "Create an account", color = P.Ink)
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.align(Alignment.CenterHorizontally).clip(RoundedCornerShape(10.dp)).clickable { model.changeSetup(serverForm = true) }.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Hint("Server: ${model.server.removePrefix("http://").removePrefix("https://")}")
            HSpace(6)
            Icon(Icons.Outlined.Edit, "Change server", Modifier.size(15.dp), tint = P.Muted)
        }
    }
}
