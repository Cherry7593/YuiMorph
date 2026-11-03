plugins {
    id("dev.kikugie.stonecutter")
}

// mod/src 当前按哪个版本书写（IDE 里看到的就是这个版本）。用 Gradle 任务 "Set active project to ..." 切换，
// 提交前用 "Reset active project" 切回 vcsVersion（26.3）。
stonecutter active "26.3"
