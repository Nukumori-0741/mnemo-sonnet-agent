package com.zaka.aura.mnemo

import java.io.File

/** sea/orch/ 重写：DAG 任务、多 Agent 编排（拓扑序真执行）、工作区隔离。 */

data class DagTask(val name: String, val description: String = "",
                   val dependsOn: List<String> = emptyList(), val worker: String = "main") {
    init { require(name.isNotBlank()) { "任务名不能为空" } }
}

class OrchestratorError(message: String, val completed: List<String>, val failed: String) :
    RuntimeException(message)

class Orchestrator(private val executor: ((DagTask, Map<String, Any?>) -> Any?)? = null) {
    val tasks = mutableListOf<DagTask>()

    fun addTask(task: DagTask): DagTask {
        require(task.name.isNotBlank()) { "任务名不能为空" }
        require(tasks.none { it.name == task.name }) { "任务重名: ${task.name}" }
        tasks.add(task)
        return task
    }

    fun topologicalOrder(): List<DagTask> {
        val byName = HashMap<String, DagTask>()
        for (t in tasks) {
            require(!byName.containsKey(t.name)) { "任务重名: ${t.name}" }
            byName[t.name] = t
        }
        for (t in tasks) for (dep in t.dependsOn) {
            require(dep != t.name) { "任务 ${t.name} 依赖自己（环）" }
            require(byName.containsKey(dep)) { "任务 ${t.name} 依赖未知任务 $dep" }
        }
        val order = mutableListOf<DagTask>()
        val state = HashMap<String, Int>() // 0未访 1在栈 2完成
        val stack = mutableListOf<String>()
        fun visit(task: DagTask) {
            when (state[task.name] ?: 0) {
                2 -> return
                1 -> throw IllegalArgumentException(
                    "依赖成环: ${(stack + task.name).joinToString(" -> ")}")
            }
            state[task.name] = 1; stack.add(task.name)
            for (dep in task.dependsOn) visit(byName.getValue(dep))
            stack.removeAt(stack.size - 1)
            state[task.name] = 2
            order.add(task)
        }
        for (t in tasks) visit(t)
        return order
    }

    /** 按拓扑序真执行；没有 executor 明确报错，不假报完成。 */
    fun run(executor: ((DagTask, Map<String, Any?>) -> Any?)? = null): Pair<List<String>, Map<String, Any?>> {
        val order = topologicalOrder()
        val fn = executor ?: this.executor
            ?: throw IllegalStateException(
                "Orchestrator.run 需要 executor 才能真执行；没有执行者不假报完成（只看顺序请用 topologicalOrder()）")
        val results = LinkedHashMap<String, Any?>()
        val completed = mutableListOf<String>()
        for (task in order) {
            val depResults = task.dependsOn.associateWith { results[it] }
            try {
                results[task.name] = fn(task, depResults)
            } catch (e: Exception) {
                throw OrchestratorError(
                    "任务 ${task.name} 执行失败: ${e.javaClass.simpleName}: ${e.message}（已完成 $completed，其余未执行）",
                    completed.toList(), task.name)
            }
            completed.add(task.name)
        }
        return completed to results
    }
}

/** 工作区隔离：子路径必须落在 root 内，绝对路径/.. 逃逸/符号链接逃逸一律拒绝。 */
class Workspace(root: File) {
    val root: File = root.canonicalFile
    init {
        require(root.path.isNotBlank()) { "workspace root 不能为空" }
        val dangerous = setOf("/", "/bin", "/boot", "/dev", "/etc", "/home", "/lib", "/lib64",
            "/opt", "/proc", "/root", "/sbin", "/sys", "/usr", "/var")
        require(this.root.path !in dangerous) { "拒绝把危险目录当作 workspace root: ${this.root.path}" }
        this.root.mkdirs()
    }

    fun path(name: String): File {
        require(name.isNotBlank()) { "workspace 子路径不能为空" }
        require(!File(name.trim()).isAbsolute) { "workspace 子路径不允许绝对路径: $name" }
        val target = File(root, name.trim()).canonicalFile
        require(target != root) { "workspace 子路径不能就是 root 本身: $name" }
        require(target.path.startsWith(root.path + File.separator)) {
            "workspace 子路径逃逸出 root: $name -> ${target.path}（root=${root.path}）"
        }
        target.mkdirs()
        val real = target.canonicalFile
        require(real.path.startsWith(root.path + File.separator)) {
            "workspace 子路径经符号链接逃逸出 root: $name -> ${real.path}"
        }
        return target
    }
}
