package subflow.app

import android.app.Application
import kotlinx.coroutines.flow.MutableStateFlow
import subflow.translation.android.AndroidEngines

class SubFlowApplication : Application() {
    internal val repository by lazy { JobRepository(this) }
    internal val engines by lazy { AndroidEngines(this) }
    internal val localModels by lazy { LocalModels(this) }
    internal val providers by lazy { SubtitleProviderCatalog(this) }
    internal val calendarLibrary by lazy { CalendarLibrary(this) }
    internal val follows by lazy { AnimeFollowStore(this) }
    internal val activeJob = MutableStateFlow<ActiveJob?>(null)
}
