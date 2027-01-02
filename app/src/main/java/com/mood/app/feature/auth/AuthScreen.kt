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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.mood.app.ui.motion.LocalReducedMotion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.R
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
    val googleSignInFailedMessage = stringResource(R.string.auth_google_sign_in_failed)

    val launchGoogleSignIn: () -> Unit = {
        scope.launch {
            viewModel.setGoogleLoading(true)
            try {
                GoogleSignInHelper.requestGoogleIdToken(context).fold(
                    onSuccess = { idToken -> viewModel.signInWithGoogleIdToken(idToken) },
                    onFailure = { error ->
                        viewModel.onGoogleSignInError(
                            error.localizedMessage ?: googleSignInFailedMessage,
                        )
                    },
                )
            } catch (ce: CancellationException) {
                viewModel.setGoogleLoading(false)
                throw ce
            }
        }
    }

    AuthScreenStatelessContent(
        uiState = uiState,
        sessionExpiredMessage = sessionExpiredMessage,
        onDismissSessionExpiredMessage = onDismissSessionExpiredMessage,
        onModeChange = viewModel::setMode,
        onDisplayNameChange = viewModel::onDisplayNameChange,
        onEmailChange = viewModel::onEmailChange,
        onPasswordChange = viewModel::onPasswordChange,
        onSubmitEmailAuth = viewModel::submitEmailAuth,
        onOpenResetPassword = viewModel::openResetPasswordDialog,
        onGoogleClick = launchGoogleSignIn,
        onResetEmailChange = viewModel::onResetEmailChange,
        onSubmitPasswordReset = viewModel::submitPasswordReset,
        onDismissResetPassword = viewModel::dismissResetPasswordDialog,
    )
}

@Composable
fun AuthScreenStatelessContent(
    uiState: AuthUiState,
    sessionExpiredMessage: String? = null,
    onDismissSessionExpiredMessage: () -> Unit = {},
    onModeChange: (AuthMode) -> Unit = {},
    onDisplayNameChange: (String) -> Unit = {},
    onEmailChange: (String) -> Unit = {},
    onPasswordChange: (String) -> Unit = {},
    onSubmitEmailAuth: () -> Unit = {},
    onOpenResetPassword: () -> Unit = {},
    onGoogleClick: () -> Unit = {},
    onResetEmailChange: (String) -> Unit = {},
    onSubmitPasswordReset: () -> Unit = {},
    onDismissResetPassword: () -> Unit = {},
) {
    val isDarkTheme = LocalIsDarkTheme.current

    MoodBackHandler(enabled = uiState.mode == AuthMode.REGISTER && !uiState.isLoading) {
        onModeChange(AuthMode.LOGIN)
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
                        onEmailChange(it)
                    },
                    onPasswordChange = onPasswordChange,
                    onSubmitLogin = onSubmitEmailAuth,
                    onForgotPasswordClick = onOpenResetPassword,
                    onGoogleClick = {
                        if (sessionExpiredMessage != null) onDismissSessionExpiredMessage()
                        onGoogleClick()
                    },
                    onNavigateToRegister = { onModeChange(AuthMode.REGISTER) },
                )

                AuthMode.REGISTER -> RegisterPage(
                    uiState = uiState,
                    onDisplayNameChange = onDisplayNameChange,
                    onEmailChange = onEmailChange,
                    onPasswordChange = onPasswordChange,
                    onSubmitRegister = onSubmitEmailAuth,
                    onGoogleClick = onGoogleClick,
                    onNavigateToLogin = { onModeChange(AuthMode.LOGIN) },
                )
            }
        }
    }

    if (uiState.showResetPasswordDialog) {
        PasswordResetDialog(
            emailInput = uiState.resetEmailInput,
            errorMessage = uiState.resetEmailError,
            isSending = uiState.isSendingReset,
            onEmailChange = onResetEmailChange,
            onConfirm = onSubmitPasswordReset,
            onDismiss = onDismissResetPassword,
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
            headline = stringResource(R.string.auth_login_headline),
            subtitle = stringResource(R.string.auth_login_subtitle),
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
                            contentDescription = stringResource(R.string.auth_dismiss_session_notice),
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
                label = stringResource(R.string.auth_email_label),
                placeholder = stringResource(R.string.auth_email_placeholder),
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
                label = stringResource(R.string.auth_password_label),
                placeholder = stringResource(R.string.auth_password_login_placeholder),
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
                        text = stringResource(R.string.auth_forgot_password),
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
                text = stringResource(R.string.auth_login_action),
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

        AuthDividerLabel(label = stringResource(R.string.auth_login_divider))

        Spacer(modifier = Modifier.height(18.dp))

        GoogleSignInButton(
            text = stringResource(R.string.auth_continue_with_google),
            isLoading = uiState.loadingSource == AuthLoadingSource.GOOGLE,
            enabled = !uiState.isLoading,
            onClick = onGoogleClick,
            modifier = Modifier.testTag(MoodTestTags.AUTH_GOOGLE_BUTTON),
        )

        Spacer(modifier = Modifier.weight(1f, fill = true))
        Spacer(modifier = Modifier.height(24.dp))

        AuthSwitchPrompt(
            prefix = "${stringResource(R.string.auth_no_account_prefix)} ",
            actionLabel = stringResource(R.string.auth_register_action),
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
                    contentDescription = stringResource(R.string.auth_back_to_login),
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        AuthBrandHeader(
            headline = stringResource(R.string.auth_register_headline),
            subtitle = stringResource(R.string.auth_register_subtitle),
            compact = true,
        )

        Spacer(modifier = Modifier.height(24.dp))

        AuthFormCard {
            AuthTextField(
                value = uiState.displayName,
                onValueChange = onDisplayNameChange,
                label = stringResource(R.string.auth_display_name_label),
                placeholder = stringResource(R.string.auth_display_name_placeholder),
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
                label = stringResource(R.string.auth_email_label),
                placeholder = stringResource(R.string.auth_email_placeholder),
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
                label = stringResource(R.string.auth_password_label),
                placeholder = stringResource(R.string.auth_password_register_placeholder),
                passwordVisible = passwordVisible,
                onToggleVisibility = { passwordVisible = !passwordVisible },
                enabled = !uiState.isLoading,
                supportingText = stringResource(R.string.auth_password_supporting_text),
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
                text = stringResource(R.string.auth_register_submit),
                isLoading = uiState.loadingSource == AuthLoadingSource.EMAIL,
                enabled = !uiState.isLoading,
                onClick = {
                    focusManager.clearFocus()
                    onSubmitRegister()
                },
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        AuthDividerLabel(label = stringResource(R.string.auth_register_divider))

        Spacer(modifier = Modifier.height(16.dp))

        GoogleSignInButton(
            text = stringResource(R.string.auth_register_with_google),
            isLoading = uiState.loadingSource == AuthLoadingSource.GOOGLE,
            enabled = !uiState.isLoading,
            onClick = onGoogleClick,
        )

        Spacer(modifier = Modifier.weight(1f, fill = true))
        Spacer(modifier = Modifier.height(20.dp))

        AuthSwitchPrompt(
            prefix = "${stringResource(R.string.auth_have_account_prefix)} ",
            actionLabel = stringResource(R.string.auth_login_action),
            enabled = !uiState.isLoading,
            onClick = onNavigateToLogin,
        )

        Spacer(modifier = Modifier.height(8.dp))
    }
}
