package com.lxstats
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import priv.kit.ui.PrivilegeUiViewModel
import priv.kit.ui.PrivilegeScaffold
import com.lxstats.runtime.priv.privilegeUiConfig
class PrivilegeActivity : ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val vm = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T =
                PrivilegeUiViewModel(application, privilegeUiConfig) as T
        })[PrivilegeUiViewModel::class.java]
        setContent { MaterialTheme { PrivilegeScaffold(viewModel = vm,
            onShowToast = { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }) } }
    }
}
