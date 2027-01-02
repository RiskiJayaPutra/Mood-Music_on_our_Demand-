package com.mood.app.feature.auth

import com.mood.app.ui.navigation.MoodBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.mood.app.ui.motion.LocalReducedMotion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.R
import com.mood.app.ui.components.MoodContentDialog
import com.mood.app.ui.theme.LocalIsDarkTheme
import com.mood.app.ui.theme.LocalMoodSemanticColors
import com.mood.app.ui.theme.MoodTestTags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Dedicated two-page authentication experience (Sign In & Register as separate animated pages)
 * adapting cleanly to both Dark and Light theme modes with password reset recovery, per-field
 * validation, and official multicolor Google Sign-In button.
 */
@Composable
fun AuthScreen(
    sessionExpiredMessage: String? = null,
    onDismissSessionExpiredMessage: () -> Unit = {},
    viewModel: AuthViewModel = hiltViewModel(),
) {
    AuthScreenContent(
        sessionExpiredMessage = sessionExpiredMessage,
        onDismissSessionExpiredMessage = onDismissSessionExpiredMessage,
        viewModel = viewModel,
    )
}

@Composable
private fun AuthScreenContent(
    sessionExpiredMessage: String?,
    onDismissSessionExpiredMessage: () -> Unit,
    viewModel: AuthViewModel,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isDarkTheme = LocalIsDarkTheme.current

    MoodBackHandler(enabled = uiState.mode == AuthMode.REGISTER && !uiState.isLoading) {
        viewModel.setMode(AuthMode.LOGIN)
    }

    val launchGoogleSignIn: () -> Unit = {
        scope.launch {
            viewModel.setGoogleLoading(true)
            try {
                GoogleSignInHelper.requestGoogleIdToken(context).fold(
                    onSuccess = { idToken -> viewModel.signInWithGoogleIdToken(idToken) },
                    onFailure = { error ->
                        viewModel.onGoogleSignInError(
                            error.localizedMessage ?: "Login dengan Google gagal.",
                        )
                    },
                )
            } catch (ce: CancellationException) {
                viewModel.setGoogleLoading(false)
                throw ce
            }
        }
    }

    val accent = MaterialTheme.colorScheme.primary
    val bgColor = MaterialTheme.colorScheme.background
    val backdropGradient = remember(accent, isDarkTheme, bgColor) {
        if (isDarkTheme) {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF0E1D17),
                    bgColor,
                    bgColor,
                ),
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    accent.copy(alpha = 0.08f),
                    bgColor,
                    bgColor,
                ),
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(backdropGradient)
            .drawWithCache {
                val glowCenter = Offset(size.width * 0.5f, size.height * 0.14f)
                val glowRadius = size.width * 0.85f
                val glowBrush = Brush.radialGradient(
                    colors = listOf(
                        accent.copy(alpha = if (isDarkTheme) 0.22f else 0.10f),
                        accent.copy(alpha = if (isDarkTheme) 0.05f else 0.02f),
                        Color.Transparent,
                    ),
                    center = glowCenter,
                    radius = glowRadius,
                )
                onDrawBehind {
                    drawCircle(
                        brush = glowBrush,
                        radius = glowRadius,
                        center = glowCenter,
                    )
                }
            }
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter,
    ) {
        val reducedMotion = LocalReducedMotion.current
        AnimatedContent(
            targetState = uiState.mode,
            transitionSpec = {
                if (reducedMotion) {
                    fadeIn(tween(120)) togetherWith fadeOut(tween(100))
                } else {
                    val forward = targetState == AuthMode.REGISTER
                    val inOffset: (Int) -> Int = { fullWidth -> if (forward) fullWidth / 4 else -fullWidth / 4 }
                    val outOffset: (Int) -> Int = { fullWidth -> if (forward) -fullWidth / 4 else fullWidth / 4 }
                    (slideInHorizontally(tween(260), inOffset) + fadeIn(tween(220))) togetherWith
                        (slideOutHorizontally(tween(220), outOffset) + fadeOut(tween(180)))
                }
            },
            label = "MoodAuthPageTransition",
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxSize(),
        ) { mode ->
            when (mode) {
                AuthMode.LOGIN -> LoginPage(
                    uiState = uiState,
                    sessionExpiredMessage = sessionExpiredMessage,
                    onDismissSessionExpiredMessage = onDismissSessionExpiredMessage,
                    onEmailChange = {
                        if (sessionExpiredMessage != null) onDismissSessionExpiredMessage()
                        viewModel.onEmailChange(it)
                    },
                    onPasswordChange = viewModel::onPasswordChange,
                    onSubmitLogin = viewModel::submitEmailAuth,
                    onForgotPasswordClick = viewModel::openResetPasswordDialog,
                    onGoogleClick = {
                        if (sessionExpiredMessage != null) onDismissSessionExpiredMessage()
                        launchGoogleSignIn()
                    },
                    onNavigateToRegister = { viewModel.setMode(AuthMode.REGISTER) },
                )

                AuthMode.REGISTER -> RegisterPage(
                    uiState = uiState,
                    onDisplayNameChange = viewModel::onDisplayNameChange,
                    onEmailChange = viewModel::onEmailChange,
                    onPasswordChange = viewModel::onPasswordChange,
                    onSubmitRegister = viewModel::submitEmailAuth,
                    onGoogleClick = launchGoogleSignIn,
                    onNavigateToLogin = { viewModel.setMode(AuthMode.LOGIN) },
                )
            }
        }
    }

    if (uiState.showResetPasswordDialog) {
        PasswordResetDialog(
            emailInput = uiState.resetEmailInput,
            errorMessage = uiState.resetEmailError,
            isSending = uiState.isSendingReset,
            onEmailChange = viewModel::onResetEmailChange,
            onConfirm = viewModel::submitPasswordReset,
            onDismiss = viewModel::dismissResetPasswordDialog,
        )
    }
}

@Composable
private fun LoginPage(
    uiState: AuthUiState,
    sessionExpiredMessage: String?,
    onDismissSessionExpiredMessage: () -> Unit,
    onEmailChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onSubmitLogin: () -> Unit,
    onForgotPasswordClick: () -> Unit,
    onGoogleClick: () -> Unit,
    onNavigateToRegister: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var passwordVisible by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(22.dp))

        AuthBrandHeader(
            headline = "Masuk ke MOOD",
            subtitle = "Lanjutkan musik, playlist, dan suasana hatimu.",
            compact = false,
        )

        AnimatedVisibility(
            visible = !sessionExpiredMessage.isNullOrBlank(),
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            val semanticColors = LocalMoodSemanticColors.current
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = semanticColors.warningContainer,
                border = BorderStroke(1.dp, semanticColors.warning.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 18.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = semanticColors.warning,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = sessionExpiredMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = semanticColors.onWarningContainer,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onDismissSessionExpiredMessage,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Tutup pemberitahuan sesi",
                            tint = semanticColors.onWarningContainer,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(28.dp))

        AuthFormCard {
            AuthTextField(
                value = uiState.email,
                onValueChange = onEmailChange,
                label = "Email",
                placeholder = "nama@email.com",
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Email,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                enabled = !uiState.isLoading,
                errorText = uiState.emailError,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Next,
                ),
                keyboardActions = KeyboardActions(
                    onNext = { focusManager.moveFocus(FocusDirection.Down) },
                ),
                modifier = Modifier.testTag(MoodTestTags.AUTH_EMAIL_FIELD),
            )

            Spacer(modifier = Modifier.height(14.dp))

            AuthPasswordField(
                value = uiState.password,
                onValueChange = onPasswordChange,
                label = "Kata Sandi",
                placeholder = "Masukkan kata sandi",
                passwordVisible = passwordVisible,
                onToggleVisibility = { passwordVisible = !passwordVisible },
                enabled = !uiState.isLoading,
                errorText = uiState.passwordError,
                onDone = {
                    focusManager.clearFocus()
                    if (!uiState.isLoading) onSubmitLogin()
                },
                modifier = Modifier.testTag(MoodTestTags.AUTH_PASSWORD_FIELD),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = onForgotPasswordClick,
                    enabled = !uiState.isLoading,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(MoodTestTags.AUTH_FORGOT_PASSWORD_BUTTON),
                ) {
                    Text(
                        text = "Lupa kata sandi?",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            AuthSuccessBanner(message = uiState.resetSuccessMessage)
            AuthErrorBanner(
                errorMessage = uiState.errorMessage.takeIf {
                    uiState.emailError == null && uiState.passwordError == null
                },
            )

            Spacer(modifier = Modifier.height(16.dp))

            AuthPrimaryButton(
                text = "Masuk",
                isLoading = uiState.loadingSource == AuthLoadingSource.EMAIL,
                enabled = !uiState.isLoading,
                onClick = {
                    focusManager.clearFocus()
                    onSubmitLogin()
                },
                modifier = Modifier.testTag(MoodTestTags.AUTH_SUBMIT_BUTTON),
            )
        }

        Spacer(modifier = Modifier.height(22.dp))

        AuthDividerLabel(label = "atau lanjutkan dengan")

        Spacer(modifier = Modifier.height(18.dp))

        GoogleSignInButton(
            text = "Lanjutkan dengan Google",
            isLoading = uiState.loadingSource == AuthLoadingSource.GOOGLE,
            enabled = !uiState.isLoading,
            onClick = onGoogleClick,
            modifier = Modifier.testTag(MoodTestTags.AUTH_GOOGLE_BUTTON),
        )

        Spacer(modifier = Modifier.weight(1f, fill = true))
        Spacer(modifier = Modifier.height(24.dp))

        AuthSwitchPrompt(
            prefix = "Belum punya akun? ",
            actionLabel = "Daftar",
            enabled = !uiState.isLoading,
            onClick = onNavigateToRegister,
        )

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun RegisterPage(
    uiState: AuthUiState,
    onDisplayNameChange: (String) -> Unit,
    onEmailChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onSubmitRegister: () -> Unit,
    onGoogleClick: () -> Unit,
    onNavigateToLogin: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var passwordVisible by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onNavigateToLogin,
                enabled = !uiState.isLoading,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Kembali ke halaman masuk",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        AuthBrandHeader(
            headline = "Buat Akun MOOD",
            subtitle = "Simpan lagu favorit, sinkronkan playlist, dan nikmati rekomendasi personal.",
            compact = true,
        )

        Spacer(modifier = Modifier.height(24.dp))

        AuthFormCard {
            AuthTextField(
                value = uiState.displayName,
                onValueChange = onDisplayNameChange,
                label = "Nama Tampilan",
                placeholder = "Nama panggilanmu",
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                enabled = !uiState.isLoading,
                errorText = uiState.displayNameError,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Next,
                ),
                keyboardActions = KeyboardActions(
                    onNext = { focusManager.moveFocus(FocusDirection.Down) },
                ),
            )

            Spacer(modifier = Modifier.height(14.dp))

            AuthTextField(
                value = uiState.email,
                onValueChange = onEmailChange,
                label = "Email",
                placeholder = "nama@email.com",
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Email,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                enabled = !uiState.isLoading,
                errorText = uiState.emailError,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Next,
                ),
                keyboardActions = KeyboardActions(
                    onNext = { focusManager.moveFocus(FocusDirection.Down) },
                ),
            )

            Spacer(modifier = Modifier.height(14.dp))

            AuthPasswordField(
                value = uiState.password,
                onValueChange = onPasswordChange,
                label = "Kata Sandi",
                placeholder = "Minimal 6 karakter",
                passwordVisible = passwordVisible,
                onToggleVisibility = { passwordVisible = !passwordVisible },
                enabled = !uiState.isLoading,
                supportingText = "Gunakan minimal 6 karakter agar akunmu aman.",
                errorText = uiState.passwordError,
                onDone = {
                    focusManager.clearFocus()
                    if (!uiState.isLoading) onSubmitRegister()
                },
            )

            AuthErrorBanner(
                errorMessage = uiState.errorMessage.takeIf {
                    uiState.displayNameError == null &&
                        uiState.emailError == null &&
                        uiState.passwordError == null
                },
            )

            Spacer(modifier = Modifier.height(22.dp))

            AuthPrimaryButton(
                text = "Daftar Sekarang",
                isLoading = uiState.loadingSource == AuthLoadingSource.EMAIL,
                enabled = !uiState.isLoading,
                onClick = {
                    focusManager.clearFocus()
                    onSubmitRegister()
                },
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        AuthDividerLabel(label = "atau daftar cepat dengan")

        Spacer(modifier = Modifier.height(16.dp))

        GoogleSignInButton(
            text = "Daftar dengan Google",
            isLoading = uiState.loadingSource == AuthLoadingSource.GOOGLE,
            enabled = !uiState.isLoading,
            onClick = onGoogleClick,
        )

        Spacer(modifier = Modifier.weight(1f, fill = true))
        Spacer(modifier = Modifier.height(20.dp))

        AuthSwitchPrompt(
            prefix = "Sudah punya akun? ",
            actionLabel = "Masuk",
            enabled = !uiState.isLoading,
            onClick = onNavigateToLogin,
        )

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun AuthBrandHeader(
    headline: String,
    subtitle: String,
    compact: Boolean,
) {
    val accent = MaterialTheme.colorScheme.primary
    val isDarkTheme = LocalIsDarkTheme.current
    val logoSize = if (compact) 68.dp else 84.dp

    Surface(
        shape = CircleShape,
        color = if (isDarkTheme) Color(0xFF12231B) else accent.copy(alpha = 0.12f),
        border = BorderStroke(1.5.dp, accent.copy(alpha = if (isDarkTheme) 0.45f else 0.35f)),
        shadowElevation = if (isDarkTheme) 10.dp else 4.dp,
        modifier = Modifier.size(logoSize),
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_launcher_foreground),
            contentDescription = "Logo MOOD",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape),
        )
    }

    Spacer(modifier = Modifier.height(if (compact) 14.dp else 18.dp))

    Text(
        text = "MOOD",
        style = MaterialTheme.typography.labelLarge.copy(
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = androidx.compose.ui.unit.TextUnit(3f, androidx.compose.ui.unit.TextUnitType.Sp),
        ),
        color = accent,
    )

    Spacer(modifier = Modifier.height(6.dp))

    Text(
        text = headline,
        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onBackground,
        textAlign = TextAlign.Center,
    )

    Spacer(modifier = Modifier.height(6.dp))

    Text(
        text = subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 8.dp),
    )
}

@Composable
private fun AuthFormCard(
    content: @Composable () -> Unit,
) {
    val isDarkTheme = LocalIsDarkTheme.current
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = if (isDarkTheme) {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = if (isDarkTheme) 0.9f else 0.6f)),
        tonalElevation = if (isDarkTheme) 2.dp else 1.dp,
        shadowElevation = if (isDarkTheme) 0.dp else 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 22.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun AuthTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    leadingIcon: @Composable () -> Unit,
    enabled: Boolean,
    errorText: String? = null,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    modifier: Modifier = Modifier,
) {
    val isDarkTheme = LocalIsDarkTheme.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = {
            Text(
                placeholder,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
            )
        },
        leadingIcon = leadingIcon,
        isError = !errorText.isNullOrBlank(),
        supportingText = errorText?.takeIf { it.isNotBlank() }?.let { err ->
            { Text(text = err, color = MaterialTheme.colorScheme.error) }
        },
        singleLine = true,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDarkTheme) 0.65f else 0.45f),
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDarkTheme) 0.45f else 0.30f),
        ),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun AuthPasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    passwordVisible: Boolean,
    onToggleVisibility: () -> Unit,
    enabled: Boolean,
    onDone: () -> Unit,
    supportingText: String? = null,
    errorText: String? = null,
    modifier: Modifier = Modifier,
) {
    val isDarkTheme = LocalIsDarkTheme.current
    val resolvedSupporting = errorText?.takeIf { it.isNotBlank() } ?: supportingText
    val hasError = !errorText.isNullOrBlank()
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = {
            Text(
                placeholder,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
            )
        },
        leadingIcon = {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        isError = hasError,
        supportingText = resolvedSupporting?.let { text ->
            {
                Text(
                    text = text,
                    color = if (hasError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        },
        singleLine = true,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDarkTheme) 0.65f else 0.45f),
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDarkTheme) 0.45f else 0.30f),
        ),
        visualTransformation = if (passwordVisible) {
            VisualTransformation.None
        } else {
            PasswordVisualTransformation()
        },
        trailingIcon = {
            IconButton(
                onClick = onToggleVisibility,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = if (passwordVisible) "Sembunyikan kata sandi" else "Tampilkan kata sandi",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun AuthErrorBanner(errorMessage: String?) {
    AnimatedVisibility(
        visible = !errorMessage.isNullOrBlank(),
        enter = fadeIn(tween(160)) + expandVertically(tween(180)),
        exit = fadeOut(tween(120)) + shrinkVertically(tween(140)),
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .semantics { liveRegion = LiveRegionMode.Assertive },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(18.dp),
                )
                Text(
                    text = errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun AuthSuccessBanner(message: String?) {
    AnimatedVisibility(
        visible = !message.isNullOrBlank(),
        enter = fadeIn(tween(160)) + expandVertically(tween(180)),
        exit = fadeOut(tween(120)) + shrinkVertically(tween(140)),
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircleOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(18.dp),
                )
                Text(
                    text = message.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun PasswordResetDialog(
    emailInput: String,
    errorMessage: String?,
    isSending: Boolean,
    onEmailChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    MoodContentDialog(
        title = "Atur ulang kata sandi",
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !isSending,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                if (isSending) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text("Kirim Tautan")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSending,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Batal")
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = "Masukkan email akun MOOD-mu. Kami akan mengirimkan tautan untuk membuat kata sandi baru.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = emailInput,
                onValueChange = onEmailChange,
                label = { Text("Email") },
                placeholder = { Text("nama@email.com") },
                isError = !errorMessage.isNullOrBlank(),
                supportingText = errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                    { Text(text = err, color = MaterialTheme.colorScheme.error) }
                },
                singleLine = true,
                enabled = !isSending,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = { if (!isSending) onConfirm() },
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun AuthPrimaryButton(
    text: String,
    isLoading: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        enabled = enabled && !isLoading,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp),
        shape = RoundedCornerShape(27.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.4.dp,
                color = MaterialTheme.colorScheme.onPrimary,
            )
        } else {
            Text(
                text = text,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            )
        }
    }
}

@Composable
private fun AuthDividerLabel(label: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outline,
        )
        Text(
            text = "  $label  ",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outline,
        )
    }
}

@Composable
private fun GoogleSignInButton(
    text: String,
    isLoading: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDarkTheme = LocalIsDarkTheme.current
    Button(
        onClick = onClick,
        enabled = enabled && !isLoading,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp),
        shape = RoundedCornerShape(27.dp),
        border = if (isDarkTheme) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isDarkTheme) Color(0xFFF8FAFC) else Color.White,
            contentColor = Color(0xFF111827),
            disabledContainerColor = if (isDarkTheme) {
                Color(0xFFF8FAFC).copy(alpha = 0.5f)
            } else {
                Color.White.copy(alpha = 0.6f)
            },
            disabledContentColor = Color(0xFF111827).copy(alpha = 0.5f),
        ),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = if (isDarkTheme) 2.dp else 1.dp),
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.2.dp,
                color = Color(0xFF111827),
            )
            Spacer(modifier = Modifier.width(12.dp))
        } else {
            GoogleLogoIcon(modifier = Modifier.size(22.dp))
            Spacer(modifier = Modifier.width(12.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

/**
 * Crisp 4-color official Google "G" emblem rendered natively on Compose Canvas.
 */
@Composable
private fun GoogleLogoIcon(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val strokeWidth = size.minDimension * 0.21f
        val inset = strokeWidth / 2f
        val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
        val topLeft = Offset(inset, inset)

        // Red top arc
        drawArc(
            color = Color(0xFFEA4335),
            startAngle = -145f,
            sweepAngle = 102f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
        )
        // Yellow left arc
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 145f,
            sweepAngle = 72f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
        )
        // Green bottom arc
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 42f,
            sweepAngle = 106f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
        )
        // Blue right-bottom arc
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = -5f,
            sweepAngle = 52f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
        )
        // Blue horizontal crossbar of the "G"
        val midY = size.height * 0.50f
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(size.width * 0.51f, midY),
            end = Offset(size.width - inset * 0.35f, midY),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Butt,
        )
    }
}

@Composable
private fun AuthSwitchPrompt(
    prefix: String,
    actionLabel: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            text = prefix,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = actionLabel,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.primary,
        )
    }
}
