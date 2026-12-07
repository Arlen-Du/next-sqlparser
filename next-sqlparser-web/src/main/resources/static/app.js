(function () {
    "use strict";

    const SVG_NS = "http://www.w3.org/2000/svg";

    const ROLE_COLORS = {
        SOURCE: { header: "#0ea5e9", soft: "#f0f9ff", border: "#bae6fd", label: "SOURCE" },
        INTERMEDIATE: { header: "#8b5cf6", soft: "#f5f3ff", border: "#ddd6fe", label: "MID" },
        VIEW: { header: "#f59e0b", soft: "#fffbeb", border: "#fde68a", label: "VIEW" },
        TARGET: { header: "#10b981", soft: "#ecfdf5", border: "#a7f3d0", label: "TARGET" },
        RESULT: { header: "#6366f1", soft: "#eef2ff", border: "#c7d2fe", label: "RESULT" }
    };

    const state = {
        engines: [],
        lastResponse: null,
        selectedStmtIndex: -1, // -1 表示合并全局视图，>=0 表示单条语句索引
        graphMode: "column",   // "column" | "table"
        layout: null,          // { nodes: Map<id, layoutNode>, width, height }
        transform: { x: 40, y: 40, scale: 1 },
        selection: null,       // { type: "column" | "table", id: string }
        isPanning: false,
        panStart: { x: 0, y: 0 },
        dragNode: null
    };

    // DOM 元素引用
    const el = {
        engineSelect: document.getElementById("engineSelect"),
        sampleSelect: document.getElementById("sampleSelect"),
        envToggleBtn: document.getElementById("envToggleBtn"),
        envBadge: document.getElementById("envBadge"),
        envPanel: document.getElementById("envPanel"),
        defaultCatalogInput: document.getElementById("defaultCatalogInput"),
        defaultDatabaseInput: document.getElementById("defaultDatabaseInput"),
        metaTabs: document.getElementById("metaTabs"),
        dotDdl: document.getElementById("dotDdl"),
        dotJson: document.getElementById("dotJson"),
        dotJdbc: document.getElementById("dotJdbc"),
        ddlMetadataInput: document.getElementById("ddlMetadataInput"),
        fillSampleDdlBtn: document.getElementById("fillSampleDdlBtn"),
        clearDdlBtn: document.getElementById("clearDdlBtn"),
        metadataInput: document.getElementById("metadataInput"),
        fillSampleJsonBtn: document.getElementById("fillSampleJsonBtn"),
        clearJsonBtn: document.getElementById("clearJsonBtn"),
        jdbcEnabledInput: document.getElementById("jdbcEnabledInput"),
        jdbcUrlInput: document.getElementById("jdbcUrlInput"),
        jdbcUserInput: document.getElementById("jdbcUserInput"),
        jdbcPasswordInput: document.getElementById("jdbcPasswordInput"),
        jdbcDialectSelect: document.getElementById("jdbcDialectSelect"),
        jdbcDriverInput: document.getElementById("jdbcDriverInput"),
        testJdbcBtn: document.getElementById("testJdbcBtn"),
        clearJdbcCacheBtn: document.getElementById("clearJdbcCacheBtn"),
        jdbcStatusMsg: document.getElementById("jdbcStatusMsg"),
        parseBtn: document.getElementById("parseBtn"),
        exportPngBtn: document.getElementById("exportPngBtn"),
        exportSvgBtn: document.getElementById("exportSvgBtn"),
        exportJsonBtn: document.getElementById("exportJsonBtn"),
        sqlEditor: document.getElementById("sqlEditor"),
        lineNumbers: document.getElementById("lineNumbers"),
        clearSqlBtn: document.getElementById("clearSqlBtn"),
        errorBanner: document.getElementById("errorBanner"),
        errorDetail: document.getElementById("errorDetail"),
        stmtBar: document.getElementById("stmtBar"),
        stmtTabs: document.getElementById("stmtTabs"),
        viewTabs: document.getElementById("viewTabs"),
        statsBadge: document.getElementById("statsBadge"),
        appVersion: document.getElementById("appVersion"),
        graphModeToggle: document.getElementById("graphModeToggle"),
        zoomOutBtn: document.getElementById("zoomOutBtn"),
        zoomInBtn: document.getElementById("zoomInBtn"),
        zoomLabel: document.getElementById("zoomLabel"),
        fitViewBtn: document.getElementById("fitViewBtn"),
        resetLayoutBtn: document.getElementById("resetLayoutBtn"),
        graphContainer: document.getElementById("graphContainer"),
        emptyState: document.getElementById("emptyState"),
        lineageSvg: document.getElementById("lineageSvg"),
        inspectorBar: document.getElementById("inspectorBar"),
        inspectorTitle: document.getElementById("inspectorTitle"),
        inspectorBody: document.getElementById("inspectorBody"),
        clearSelectionBtn: document.getElementById("clearSelectionBtn"),
        columnsTableBody: document.getElementById("columnsTableBody"),
        conditionsTableBody: document.getElementById("conditionsTableBody"),
        tablesTableBody: document.getElementById("tablesTableBody"),
        jsonPreview: document.getElementById("jsonPreview"),
        copyJsonBtn: document.getElementById("copyJsonBtn"),
        downloadJsonBtn2: document.getElementById("downloadJsonBtn2"),
        toast: document.getElementById("toast")
    };

    // ===================== 初始化 =====================

    async function init() {
        bindEvents();
        updateLineNumbers();
        loadAppInfo();
        await loadEngines();
    }

    async function loadAppInfo() {
        try {
            const resp = await fetch("/api/info");
            if (!resp.ok) return;
            const info = await resp.json();
            if (info && info.version && el.appVersion) {
                el.appVersion.textContent = "v" + info.version;
            }
        } catch (_) {
        }
    }

    async function loadEngines() {
        try {
            const resp = await fetch("/api/engines");
            const data = await resp.json();
            state.engines = Array.isArray(data) ? data : [];
            el.engineSelect.innerHTML = "";
            state.engines.forEach(eng => {
                const opt = document.createElement("option");
                opt.value = eng.id;
                opt.textContent = eng.name;
                el.engineSelect.appendChild(opt);
            });
            // 默认优先选中 HuaweiDWS（若存在）
            if (state.engines.some(e => e.id === "HuaweiDWS")) {
                el.engineSelect.value = "HuaweiDWS";
            }
            populateSamples(true);
        } catch (err) {
            showToast("加载引擎列表失败: " + err.message);
        }
    }

    function populateSamples(applyFirst) {
        const currentEngine = state.engines.find(e => e.id === el.engineSelect.value);
        const samples = (currentEngine && currentEngine.samples) || [];
        el.sampleSelect.innerHTML = "";

        const placeholder = document.createElement("option");
        placeholder.value = "";
        placeholder.textContent = samples.length ? "-- 选择示例 SQL --" : "暂无示例";
        el.sampleSelect.appendChild(placeholder);

        samples.forEach((s, idx) => {
            const opt = document.createElement("option");
            opt.value = String(idx);
            opt.textContent = s.title;
            el.sampleSelect.appendChild(opt);
        });

        if (applyFirst && samples.length > 0) {
            el.sampleSelect.value = "0";
            el.sqlEditor.value = samples[0].sql;
            updateLineNumbers();
            parseCurrentSql();
        }
    }

    // ===================== 事件绑定 =====================

    function bindEvents() {
        el.engineSelect.addEventListener("change", () => populateSamples(true));

        el.sampleSelect.addEventListener("change", () => {
            const idx = el.sampleSelect.value;
            if (idx === "") return;
            const currentEngine = state.engines.find(e => e.id === el.engineSelect.value);
            const sample = currentEngine && currentEngine.samples && currentEngine.samples[Number(idx)];
            if (sample) {
                el.sqlEditor.value = sample.sql;
                updateLineNumbers();
                parseCurrentSql();
            }
        });

        el.envToggleBtn.addEventListener("click", () => {
            const hidden = el.envPanel.classList.toggle("hidden");
            el.envToggleBtn.classList.toggle("active", !hidden);
        });

        // 元数据注入子标签页切换（DDL / JSON / JDBC）
        if (el.metaTabs) {
            el.metaTabs.addEventListener("click", e => {
                const btn = e.target.closest(".meta-tab");
                if (!btn) return;
                const targetTab = btn.dataset.metaTab;
                el.metaTabs.querySelectorAll(".meta-tab").forEach(b => b.classList.toggle("active", b === btn));
                document.querySelectorAll(".meta-pane").forEach(p => p.classList.toggle("active", p.id === "meta-pane-" + targetTab));
            });
        }

        [
            el.defaultCatalogInput,
            el.defaultDatabaseInput,
            el.ddlMetadataInput,
            el.metadataInput,
            el.jdbcEnabledInput,
            el.jdbcUrlInput
        ].forEach(inp => {
            if (!inp) return;
            inp.addEventListener("input", updateEnvIndicators);
            inp.addEventListener("change", updateEnvIndicators);
        });

        if (el.fillSampleDdlBtn) {
            el.fillSampleDdlBtn.addEventListener("click", () => {
                el.ddlMetadataInput.value =
                    "CREATE TABLE ods.orders (\n" +
                    "    order_id BIGINT,\n" +
                    "    user_id BIGINT,\n" +
                    "    amount DECIMAL(18, 2),\n" +
                    "    status VARCHAR(32)\n" +
                    ") PARTITIONED BY (dt STRING);\n\n" +
                    "CREATE TABLE dim.users (\n" +
                    "    id BIGINT,\n" +
                    "    name VARCHAR(64),\n" +
                    "    region VARCHAR(32)\n" +
                    ");";
                updateEnvIndicators();
                showToast("已填入示例 DDL 表结构");
            });
        }

        if (el.clearDdlBtn) {
            el.clearDdlBtn.addEventListener("click", () => {
                el.ddlMetadataInput.value = "";
                updateEnvIndicators();
            });
        }

        if (el.fillSampleJsonBtn) {
            el.fillSampleJsonBtn.addEventListener("click", () => {
                el.metadataInput.value = JSON.stringify({
                    "ods.orders": ["order_id", "user_id", "amount", "status", "dt"],
                    "dim.users": ["id", "name", "region"]
                }, null, 2);
                updateEnvIndicators();
                showToast("已填入示例 JSON 元数据");
            });
        }

        if (el.clearJsonBtn) {
            el.clearJsonBtn.addEventListener("click", () => {
                el.metadataInput.value = "";
                updateEnvIndicators();
            });
        }

        if (el.testJdbcBtn) {
            el.testJdbcBtn.addEventListener("click", testJdbcConnection);
        }

        if (el.clearJdbcCacheBtn) {
            el.clearJdbcCacheBtn.addEventListener("click", clearJdbcCache);
        }

        el.parseBtn.addEventListener("click", parseCurrentSql);

        el.clearSqlBtn.addEventListener("click", () => {
            el.sqlEditor.value = "";
            updateLineNumbers();
            hideError();
            el.sqlEditor.focus();
        });

        el.sqlEditor.addEventListener("input", updateLineNumbers);
        el.sqlEditor.addEventListener("scroll", () => {
            el.lineNumbers.scrollTop = el.sqlEditor.scrollTop;
        });

        el.sqlEditor.addEventListener("keydown", e => {
            if ((e.metaKey || e.ctrlKey) && e.key === "Enter") {
                e.preventDefault();
                parseCurrentSql();
            } else if (e.key === "Tab") {
                e.preventDefault();
                const start = el.sqlEditor.selectionStart;
                const end = el.sqlEditor.selectionEnd;
                el.sqlEditor.value = el.sqlEditor.value.substring(0, start) + "    " + el.sqlEditor.value.substring(end);
                el.sqlEditor.selectionStart = el.sqlEditor.selectionEnd = start + 4;
                updateLineNumbers();
            }
        });

        // 视图标签页切换
        el.viewTabs.addEventListener("click", e => {
            const btn = e.target.closest(".view-tab");
            if (!btn) return;
            const tab = btn.dataset.tab;
            el.viewTabs.querySelectorAll(".view-tab").forEach(b => b.classList.toggle("active", b === btn));
            document.querySelectorAll(".tab-content").forEach(c => c.classList.toggle("active", c.id === "tab-" + tab));
        });

        // 血缘图模式切换（字段级 / 表级）
        el.graphModeToggle.addEventListener("click", e => {
            const btn = e.target.closest(".seg-btn");
            if (!btn) return;
            const mode = btn.dataset.mode;
            if (mode === state.graphMode) return;
            state.graphMode = mode;
            state.selection = null;
            el.graphModeToggle.querySelectorAll(".seg-btn").forEach(b => b.classList.toggle("active", b === btn));
            renderCurrentGraph(true);
        });

        // 缩放与布局按钮
        el.zoomInBtn.addEventListener("click", () => zoomBy(1.18));
        el.zoomOutBtn.addEventListener("click", () => zoomBy(1 / 1.18));
        el.fitViewBtn.addEventListener("click", fitView);
        el.resetLayoutBtn.addEventListener("click", () => renderCurrentGraph(true));
        el.clearSelectionBtn.addEventListener("click", () => {
            state.selection = null;
            updateHighlightAndInspector();
        });

        // 导出按钮
        el.exportPngBtn.addEventListener("click", exportPng);
        el.exportSvgBtn.addEventListener("click", exportSvg);
        el.exportJsonBtn.addEventListener("click", exportJson);
        el.downloadJsonBtn2.addEventListener("click", exportJson);
        el.copyJsonBtn.addEventListener("click", copyJson);

        // SVG 拖拽平移与滚轮缩放
        initSvgPanZoom();
    }

    function updateLineNumbers() {
        const lines = el.sqlEditor.value.split("\n").length;
        let out = "";
        for (let i = 1; i <= lines; i++) {
            out += i + (i < lines ? "\n" : "");
        }
        el.lineNumbers.textContent = out;
    }

    function updateEnvIndicators() {
        const hasCat = Boolean(el.defaultCatalogInput && el.defaultCatalogInput.value.trim());
        const hasDb = Boolean(el.defaultDatabaseInput && el.defaultDatabaseInput.value.trim());
        const hasDdl = Boolean(el.ddlMetadataInput && el.ddlMetadataInput.value.trim());
        const hasJson = Boolean(el.metadataInput && el.metadataInput.value.trim());
        const hasJdbc = Boolean(el.jdbcEnabledInput && el.jdbcEnabledInput.checked && el.jdbcUrlInput.value.trim());

        if (el.dotDdl) el.dotDdl.classList.toggle("hidden", !hasDdl);
        if (el.dotJson) el.dotJson.classList.toggle("hidden", !hasJson);
        if (el.dotJdbc) el.dotJdbc.classList.toggle("hidden", !hasJdbc);

        const activeCount = [hasCat, hasDb, hasDdl, hasJson, hasJdbc].filter(Boolean).length;
        if (el.envBadge) {
            el.envBadge.textContent = String(activeCount);
            el.envBadge.classList.toggle("hidden", activeCount === 0);
        }
    }

    async function testJdbcConnection() {
        const url = el.jdbcUrlInput ? el.jdbcUrlInput.value.trim() : "";
        if (!url) {
            setJdbcStatus(false, "请先填写 JDBC URL");
            return;
        }
        el.testJdbcBtn.disabled = true;
        el.testJdbcBtn.textContent = "连接中...";
        setJdbcStatus(null, "正在连接数据库...");

        try {
            const resp = await fetch("/api/metadata/test-jdbc", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({
                    engine: el.engineSelect.value,
                    url,
                    username: el.jdbcUserInput.value.trim() || null,
                    password: el.jdbcPasswordInput.value || null,
                    driverClassName: el.jdbcDriverInput.value.trim() || null,
                    dialect: el.jdbcDialectSelect.value || "AUTO"
                })
            });
            const data = await resp.json();
            if (data.success) {
                if (el.jdbcEnabledInput && !el.jdbcEnabledInput.checked) {
                    el.jdbcEnabledInput.checked = true;
                    updateEnvIndicators();
                }
                const prod = [data.databaseProductName, data.databaseProductVersion].filter(Boolean).join(" ");
                setJdbcStatus(true, `连接成功：${prod || "JDBC"}（策略: ${data.resolvedDialect}，耗时 ${data.elapsedMs}ms）`);
            } else {
                setJdbcStatus(false, "连接失败：" + (data.errorMessage || "未知错误"));
            }
        } catch (err) {
            setJdbcStatus(false, "请求失败：" + err.message);
        } finally {
            el.testJdbcBtn.disabled = false;
            el.testJdbcBtn.textContent = "测试连接";
        }
    }

    async function clearJdbcCache() {
        el.clearJdbcCacheBtn.disabled = true;
        try {
            const resp = await fetch("/api/metadata/clear-cache", { method: "POST" });
            const data = await resp.json();
            if (data.success) {
                showToast(data.message || "已清空元数据缓存");
                setJdbcStatus(true, "服务端元数据缓存已清空，下次解析将重新拉取表结构");
            }
        } catch (err) {
            showToast("清空缓存失败: " + err.message);
        } finally {
            el.clearJdbcCacheBtn.disabled = false;
        }
    }

    function setJdbcStatus(ok, text) {
        if (!el.jdbcStatusMsg) return;
        el.jdbcStatusMsg.textContent = text || "";
        el.jdbcStatusMsg.classList.remove("ok", "err");
        if (ok === true) el.jdbcStatusMsg.classList.add("ok");
        if (ok === false) el.jdbcStatusMsg.classList.add("err");
    }

    // ===================== SQL 解析请求 =====================

    async function parseCurrentSql() {
        const sql = el.sqlEditor.value.trim();
        if (!sql) {
            showError("请输入需要解析的 SQL 语句");
            return;
        }

        let metadata = null;
        const metaRaw = el.metadataInput.value.trim();
        if (metaRaw) {
            try {
                const parsed = JSON.parse(metaRaw);
                if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
                    showError("表元数据 JSON 必须为形如 {\"table\": [\"col1\", \"col2\"]} 的对象");
                    return;
                }
                metadata = parsed;
            } catch (e) {
                showError("表元数据 JSON 格式无效: " + e.message);
                return;
            }
        }

        const ddlMetadata = el.ddlMetadataInput ? (el.ddlMetadataInput.value.trim() || null) : null;

        let jdbcConfig = null;
        if (el.jdbcEnabledInput && el.jdbcEnabledInput.checked) {
            const jdbcUrl = el.jdbcUrlInput.value.trim();
            if (!jdbcUrl) {
                showError("已勾选启用 JDBC 元数据，请填写 JDBC URL 或取消勾选");
                return;
            }
            jdbcConfig = {
                enabled: true,
                url: jdbcUrl,
                username: el.jdbcUserInput.value.trim() || null,
                password: el.jdbcPasswordInput.value || null,
                driverClassName: el.jdbcDriverInput.value.trim() || null,
                dialect: el.jdbcDialectSelect.value || "AUTO"
            };
        }

        el.parseBtn.disabled = true;
        el.parseBtn.textContent = "解析中...";
        hideError();

        try {
            const payload = {
                engine: el.engineSelect.value,
                sql,
                defaultCatalog: el.defaultCatalogInput.value.trim() || null,
                defaultDatabase: el.defaultDatabaseInput.value.trim() || null,
                metadata,
                ddlMetadata,
                jdbcConfig
            };

            const resp = await fetch("/api/parse", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify(payload)
            });
            const data = await resp.json();

            if (!data.success) {
                let msg = data.errorMessage || "未知解析错误";
                if (data.errorLine != null) {
                    msg = `第 ${data.errorLine} 行` + (data.errorColumn != null ? `第 ${data.errorColumn} 列` : "") + `: ${msg}`;
                }
                showError(msg);
                return;
            }

            state.lastResponse = data;
            state.selectedStmtIndex = -1;
            state.selection = null;

            el.exportPngBtn.disabled = false;
            el.exportSvgBtn.disabled = false;
            el.exportJsonBtn.disabled = false;

            renderStatementBar(data);
            renderAllViews();
        } catch (err) {
            showError("请求服务失败: " + err.message);
        } finally {
            el.parseBtn.disabled = false;
            el.parseBtn.textContent = "解析血缘";
        }
    }

    function showError(msg) {
        el.errorDetail.textContent = msg;
        el.errorBanner.classList.remove("hidden");
    }

    function hideError() {
        el.errorBanner.classList.add("hidden");
    }

    // ===================== 多语句切换 =====================

    function renderStatementBar(data) {
        const stmts = data.statements || [];
        if (stmts.length <= 1) {
            el.stmtBar.classList.add("hidden");
            return;
        }
        el.stmtBar.classList.remove("hidden");
        el.stmtTabs.innerHTML = "";

        const allBtn = document.createElement("button");
        allBtn.className = "stmt-pill" + (state.selectedStmtIndex === -1 ? " active" : "");
        allBtn.textContent = `全部合并 (${stmts.length} 条)`;
        allBtn.addEventListener("click", () => {
            state.selectedStmtIndex = -1;
            state.selection = null;
            renderStatementBar(data);
            renderAllViews();
        });
        el.stmtTabs.appendChild(allBtn);

        stmts.forEach((s, idx) => {
            const btn = document.createElement("button");
            btn.className = "stmt-pill" + (state.selectedStmtIndex === idx ? " active" : "");
            btn.textContent = `#${s.index} ${s.operatorType}`;
            btn.title = s.sql;
            btn.addEventListener("click", () => {
                state.selectedStmtIndex = idx;
                state.selection = null;
                renderStatementBar(data);
                renderAllViews();
            });
            el.stmtTabs.appendChild(btn);
        });
    }

    function getActiveGraphData() {
        if (!state.lastResponse) return null;
        if (state.selectedStmtIndex === -1) {
            return state.lastResponse.mergedGraph;
        }
        const stmt = state.lastResponse.statements[state.selectedStmtIndex];
        return stmt ? stmt.graph : null;
    }

    function getActiveStatements() {
        if (!state.lastResponse) return [];
        if (state.selectedStmtIndex === -1) {
            return state.lastResponse.statements || [];
        }
        const stmt = state.lastResponse.statements[state.selectedStmtIndex];
        return stmt ? [stmt] : [];
    }

    function renderAllViews() {
        const graph = getActiveGraphData();
        const nodeCount = graph && graph.nodes ? graph.nodes.length : 0;
        const colEdgeCount = graph && graph.columnEdges ? graph.columnEdges.length : 0;
        const elapsed = state.lastResponse ? state.lastResponse.elapsedMs : 0;
        el.statsBadge.textContent = `${nodeCount} 张表 · ${colEdgeCount} 条字段血缘 · ${elapsed} ms`;

        renderCurrentGraph(true);
        renderDetailTables();
        renderJsonView();
    }

    // ===================== 交互式 SVG 血缘图渲染 =====================

    const HEADER_H = 38;
    const ROW_H = 26;
    const CARD_PAD_BOTTOM = 8;
    const LEVEL_GAP = 140;
    const NODE_GAP = 28;

    function computeLayout(graph) {
        const nodes = (graph && graph.nodes) || [];
        const isColumnMode = state.graphMode === "column";

        // 按 level 分组
        const levelGroups = new Map();
        nodes.forEach(n => {
            const lv = n.level || 0;
            if (!levelGroups.has(lv)) levelGroups.set(lv, []);
            levelGroups.get(lv).push(n);
        });

        const sortedLevels = Array.from(levelGroups.keys()).sort((a, b) => a - b);
        const layoutNodes = new Map();

        let cursorX = 50;
        let maxHeight = 0;

        sortedLevels.forEach(lv => {
            const group = levelGroups.get(lv);
            let colWidth = 220;

            // 计算该列最大宽度
            group.forEach(n => {
                const titleLen = (n.label || n.id || "").length;
                let maxTextLen = titleLen + 8;
                if (isColumnMode && n.columns) {
                    n.columns.forEach(c => {
                        const badgeLen = (c.conditionTypes && c.conditionTypes.length) ? 8 : 0;
                        maxTextLen = Math.max(maxTextLen, (c.name || "").length + badgeLen);
                    });
                }
                colWidth = Math.max(colWidth, Math.min(340, maxTextLen * 7.6 + 44));
            });

            let cursorY = 50;
            group.forEach(n => {
                const cols = (isColumnMode && n.columns) ? n.columns : [];
                const height = isColumnMode
                    ? HEADER_H + Math.max(1, cols.length) * ROW_H + CARD_PAD_BOTTOM
                    : 64;

                const colYMap = new Map();
                cols.forEach((c, i) => {
                    colYMap.set(c.id, HEADER_H + i * ROW_H + ROW_H / 2);
                });

                layoutNodes.set(n.id, {
                    data: n,
                    x: cursorX,
                    y: cursorY,
                    width: colWidth,
                    height,
                    colYMap
                });
                cursorY += height + NODE_GAP;
            });

            maxHeight = Math.max(maxHeight, cursorY);
            cursorX += colWidth + LEVEL_GAP;
        });

        return {
            nodes: layoutNodes,
            width: Math.max(cursorX, 400),
            height: Math.max(maxHeight + 40, 300)
        };
    }

    function renderCurrentGraph(resetLayout) {
        const graph = getActiveGraphData();
        if (!graph || !graph.nodes || graph.nodes.length === 0) {
            el.emptyState.classList.remove("hidden");
            el.lineageSvg.classList.add("hidden");
            el.inspectorBar.classList.add("hidden");
            return;
        }

        el.emptyState.classList.add("hidden");
        el.lineageSvg.classList.remove("hidden");

        if (resetLayout || !state.layout) {
            state.layout = computeLayout(graph);
        }

        drawSvg(graph);
        if (resetLayout) {
            fitView();
        } else {
            applyTransform();
        }
        updateHighlightAndInspector();
    }

    function drawSvg(graph) {
        const svg = el.lineageSvg;
        svg.innerHTML = "";

        // Defs: 箭头标记 & 阴影滤镜
        const defs = svgEl("defs");
        defs.appendChild(createArrowMarker("arrow-default", "#94a3b8"));
        defs.appendChild(createArrowMarker("arrow-active", "#2563eb"));
        defs.appendChild(createArrowMarker("arrow-table", "#64748b"));

        const filter = svgEl("filter", { id: "card-shadow", x: "-10%", y: "-10%", width: "120%", height: "120%" });
        filter.appendChild(svgEl("feDropShadow", {
            dx: "0", dy: "2", stdDeviation: "3", "flood-color": "#0f172a", "flood-opacity": "0.08"
        }));
        defs.appendChild(filter);
        svg.appendChild(defs);

        const viewport = svgEl("g", { id: "svgViewport" });
        const edgesLayer = svgEl("g", { id: "edgesLayer" });
        const nodesLayer = svgEl("g", { id: "nodesLayer" });

        viewport.appendChild(edgesLayer);
        viewport.appendChild(nodesLayer);
        svg.appendChild(viewport);

        // 绘制边
        renderEdges(graph, edgesLayer);

        // 绘制节点
        const isColumnMode = state.graphMode === "column";
        state.layout.nodes.forEach(nodeLayout => {
            const g = createTableCard(nodeLayout, isColumnMode);
            nodesLayer.appendChild(g);
        });
    }

    function createArrowMarker(id, color) {
        const marker = svgEl("marker", {
            id,
            viewBox: "0 0 10 10",
            refX: "8.5",
            refY: "5",
            markerWidth: "7",
            markerHeight: "7",
            orient: "auto-start-reverse"
        });
        marker.appendChild(svgEl("path", { d: "M 0 1.5 L 9 5 L 0 8.5 z", fill: color }));
        return marker;
    }

    function renderEdges(graph, edgesLayer) {
        edgesLayer.innerHTML = "";
        const isColumnMode = state.graphMode === "column";

        if (isColumnMode) {
            (graph.columnEdges || []).forEach(edge => {
                const srcNode = state.layout.nodes.get(edge.sourceTable);
                const tgtNode = state.layout.nodes.get(edge.targetTable);
                if (!srcNode || !tgtNode) return;

                const sy = srcNode.y + (srcNode.colYMap.get(edge.sourceId) ?? HEADER_H + 13);
                const ty = tgtNode.y + (tgtNode.colYMap.get(edge.targetId) ?? HEADER_H + 13);
                const isSelfLoop = edge.sourceTable === edge.targetTable;
                const sx = srcNode.x + srcNode.width;
                const tx = isSelfLoop ? (tgtNode.x + tgtNode.width) : tgtNode.x;
                const pathD = isSelfLoop ? selfLoopBezierPath(sx, sy, ty) : bezierPath(sx, sy, tx, ty);

                const path = svgEl("path", {
                    d: pathD,
                    fill: "none",
                    stroke: "#94a3b8",
                    "stroke-width": "1.6",
                    "marker-end": "url(#arrow-default)",
                    class: "lineage-edge",
                    "data-source-id": edge.sourceId,
                    "data-target-id": edge.targetId,
                    "data-source-table": edge.sourceTable,
                    "data-target-table": edge.targetTable,
                    "data-expression": edge.expression || ""
                });
                edgesLayer.appendChild(path);
            });
        } else {
            (graph.tableEdges || []).forEach(edge => {
                const srcNode = state.layout.nodes.get(edge.source);
                const tgtNode = state.layout.nodes.get(edge.target);
                if (!srcNode || !tgtNode) return;

                const sx = srcNode.x + srcNode.width;
                const sy = srcNode.y + srcNode.height / 2;
                const tx = tgtNode.x;
                const ty = tgtNode.y + tgtNode.height / 2;

                const g = svgEl("g", {
                    class: "lineage-edge-group",
                    "data-source-table": edge.source,
                    "data-target-table": edge.target
                });

                const path = svgEl("path", {
                    d: bezierPath(sx, sy, tx, ty),
                    fill: "none",
                    stroke: "#64748b",
                    "stroke-width": "2",
                    "marker-end": "url(#arrow-table)",
                    class: "lineage-edge",
                    "data-source-table": edge.source,
                    "data-target-table": edge.target
                });
                g.appendChild(path);

                // 在连线中点展示操作类型标签
                const mx = (sx + tx) / 2;
                const my = (sy + ty) / 2;
                const labelText = edge.operatorType || "SELECT";
                const pillW = Math.max(54, labelText.length * 6.5 + 14);
                g.appendChild(svgEl("rect", {
                    x: mx - pillW / 2,
                    y: my - 10,
                    width: pillW,
                    height: 20,
                    rx: 10,
                    fill: "#ffffff",
                    stroke: "#cbd5e1",
                    "stroke-width": "1"
                }));
                const text = svgEl("text", {
                    x: mx,
                    y: my + 3.5,
                    "text-anchor": "middle",
                    "font-size": "10",
                    "font-weight": "600",
                    "font-family": "-apple-system, BlinkMacSystemFont, sans-serif",
                    fill: "#475569"
                });
                text.textContent = labelText;
                g.appendChild(text);

                edgesLayer.appendChild(g);
            });
        }
    }

    function createTableCard(nodeLayout, isColumnMode) {
        const { data, x, y, width, height } = nodeLayout;
        const theme = ROLE_COLORS[data.role] || ROLE_COLORS.SOURCE;

        const g = svgEl("g", {
            class: "table-card",
            "data-table-id": data.id,
            transform: `translate(${x}, ${y})`
        });

        // 卡片外框
        g.appendChild(svgEl("rect", {
            x: 0, y: 0, width, height, rx: 8, ry: 8,
            fill: "#ffffff",
            stroke: theme.border,
            "stroke-width": "1.5",
            filter: "url(#card-shadow)",
            class: "card-bg"
        }));

        // 表头背景
        const headerRect = svgEl("path", {
            d: `M 0 8 Q 0 0 8 0 L ${width - 8} 0 Q ${width} 0 ${width} 8 L ${width} ${HEADER_H} L 0 ${HEADER_H} Z`,
            fill: theme.header,
            style: "cursor: move;"
        });
        g.appendChild(headerRect);

        // 表名文本
        const title = svgEl("text", {
            x: 12,
            y: 23,
            "font-size": "12.5",
            "font-weight": "600",
            "font-family": "Menlo, Monaco, Consolas, monospace",
            fill: "#ffffff",
            style: "pointer-events: none;"
        });
        title.textContent = truncateText(data.label, Math.floor((width - 74) / 7.5));
        g.appendChild(title);

        // 角色小标签
        const badgeW = 48;
        g.appendChild(svgEl("rect", {
            x: width - badgeW - 8,
            y: 10,
            width: badgeW,
            height: 18,
            rx: 9,
            fill: "rgba(255,255,255,0.22)",
            style: "pointer-events: none;"
        }));
        const badgeText = svgEl("text", {
            x: width - badgeW / 2 - 8,
            y: 22.5,
            "text-anchor": "middle",
            "font-size": "9.5",
            "font-weight": "700",
            "font-family": "-apple-system, BlinkMacSystemFont, sans-serif",
            fill: "#ffffff",
            style: "pointer-events: none;"
        });
        badgeText.textContent = theme.label;
        g.appendChild(badgeText);

        // 拖拽表头移动节点 + 点击表头高亮整表
        let dragMoved = false;
        headerRect.addEventListener("mousedown", e => {
            if (e.button !== 0) return;
            e.stopPropagation();
            dragMoved = false;
            const pt = clientToSvg(e.clientX, e.clientY);
            state.dragNode = {
                id: data.id,
                offsetX: pt.x - nodeLayout.x,
                offsetY: pt.y - nodeLayout.y,
                onMoved: () => { dragMoved = true; }
            };
        });
        headerRect.addEventListener("click", e => {
            e.stopPropagation();
            if (dragMoved) return;
            toggleSelection("table", data.id);
        });

        if (isColumnMode) {
            const cols = data.columns || [];
            if (cols.length === 0) {
                const emptyText = svgEl("text", {
                    x: 12,
                    y: HEADER_H + 17,
                    "font-size": "11.5",
                    "font-family": "-apple-system, BlinkMacSystemFont, sans-serif",
                    fill: "#94a3b8"
                });
                emptyText.textContent = "(无展开字段)";
                g.appendChild(emptyText);
            } else {
                cols.forEach((col, i) => {
                    const rowY = HEADER_H + i * ROW_H;
                    const rowG = svgEl("g", {
                        class: "col-row",
                        "data-col-id": col.id,
                        "data-table-id": data.id,
                        style: "cursor: pointer;"
                    });

                    const defaultFill = i % 2 === 1 ? "#f8fafc" : "#ffffff";
                    rowG.appendChild(svgEl("rect", {
                        x: 1,
                        y: rowY,
                        width: width - 2,
                        height: ROW_H,
                        fill: defaultFill,
                        "data-default-fill": defaultFill,
                        class: "col-row-bg"
                    }));

                    // 左右锚点圆点
                    rowG.appendChild(svgEl("circle", {
                        cx: 0, cy: rowY + ROW_H / 2, r: 3,
                        fill: "#cbd5e1", class: "col-port"
                    }));
                    rowG.appendChild(svgEl("circle", {
                        cx: width, cy: rowY + ROW_H / 2, r: 3,
                        fill: "#cbd5e1", class: "col-port"
                    }));

                    const colText = svgEl("text", {
                        x: 12,
                        y: rowY + 17,
                        "font-size": "12",
                        "font-family": "Menlo, Monaco, Consolas, monospace",
                        fill: "#1e293b",
                        style: "pointer-events: none;"
                    });
                    const hasCond = col.conditionTypes && col.conditionTypes.length > 0;
                    colText.textContent = truncateText(col.name, Math.floor((width - (hasCond ? 76 : 24)) / 7.2));
                    rowG.appendChild(colText);

                    if (hasCond) {
                        const tag = col.conditionTypes[0].replace("_ON", "").replace("_BY", "");
                        const tagW = Math.max(38, tag.length * 6 + 10);
                        rowG.appendChild(svgEl("rect", {
                            x: width - tagW - 8,
                            y: rowY + 5,
                            width: tagW,
                            height: 16,
                            rx: 4,
                            fill: "#fef3c7",
                            stroke: "#fde68a",
                            "stroke-width": "0.8",
                            style: "pointer-events: none;"
                        }));
                        const tagText = svgEl("text", {
                            x: width - tagW / 2 - 8,
                            y: rowY + 16,
                            "text-anchor": "middle",
                            "font-size": "9",
                            "font-weight": "600",
                            "font-family": "-apple-system, BlinkMacSystemFont, sans-serif",
                            fill: "#b45309",
                            style: "pointer-events: none;"
                        });
                        tagText.textContent = tag;
                        rowG.appendChild(tagText);
                    }

                    rowG.addEventListener("click", e => {
                        e.stopPropagation();
                        toggleSelection("column", col.id);
                    });

                    g.appendChild(rowG);
                });
            }
        } else {
            // 表级模式卡片底部展示操作类型与字段数
            const sub = svgEl("text", {
                x: 12,
                y: HEADER_H + 17,
                "font-size": "11.5",
                "font-family": "-apple-system, BlinkMacSystemFont, sans-serif",
                fill: "#64748b"
            });
            const colCnt = (data.columns || []).length;
            const ops = (data.operatorTypes || []).join(", ");
            sub.textContent = `${ops || data.role} · ${colCnt} 个字段`;
            g.appendChild(sub);
        }

        return g;
    }

    function bezierPath(x1, y1, x2, y2) {
        const dx = Math.max(50, Math.abs(x2 - x1) * 0.45);
        return `M ${x1} ${y1} C ${x1 + dx} ${y1}, ${x2 - dx} ${y2}, ${x2} ${y2}`;
    }

    function selfLoopBezierPath(x, y1, y2) {
        const loopW = Math.max(42, Math.abs(y2 - y1) * 0.45 + 32);
        const dy = Math.abs(y2 - y1) < 2 ? 14 : 0;
        return `M ${x} ${y1} C ${x + loopW} ${y1 - dy}, ${x + loopW} ${y2 + dy}, ${x} ${y2}`;
    }

    // ===================== 链路高亮与表达式浮层 =====================

    function toggleSelection(type, id) {
        if (state.selection && state.selection.type === type && state.selection.id === id) {
            state.selection = null;
        } else {
            state.selection = { type, id };
        }
        updateHighlightAndInspector();
    }

    function updateHighlightAndInspector() {
        const graph = getActiveGraphData();
        const svg = el.lineageSvg;
        if (!graph || !svg) return;

        const sel = state.selection;
        const allCards = svg.querySelectorAll(".table-card");
        const allRows = svg.querySelectorAll(".col-row");
        const allEdges = svg.querySelectorAll(".lineage-edge");

        if (!sel) {
            allCards.forEach(c => c.setAttribute("opacity", "1"));
            allRows.forEach(r => {
                r.setAttribute("opacity", "1");
                const bg = r.querySelector(".col-row-bg");
                if (bg) bg.setAttribute("fill", bg.getAttribute("data-default-fill") || "#ffffff");
            });
            allEdges.forEach(e => {
                e.setAttribute("opacity", "1");
                e.setAttribute("stroke", state.graphMode === "column" ? "#94a3b8" : "#64748b");
                e.setAttribute("stroke-width", state.graphMode === "column" ? "1.6" : "2");
                e.setAttribute("marker-end", state.graphMode === "column" ? "url(#arrow-default)" : "url(#arrow-table)");
            });
            el.inspectorBar.classList.add("hidden");
            return;
        }

        const activeTables = new Set();
        const activeCols = new Set();
        const activeEdgeKeys = new Set();
        const relatedExpressions = [];

        if (sel.type === "column" && state.graphMode === "column") {
            const edges = graph.columnEdges || [];
            // BFS 向上游和下游双向追溯
            const visited = new Set([sel.id]);
            const queueUp = [sel.id];
            const queueDown = [sel.id];

            while (queueUp.length > 0) {
                const cur = queueUp.shift();
                edges.forEach(e => {
                    if (e.targetId === cur) {
                        activeEdgeKeys.add(e.sourceId + "->" + e.targetId);
                        if (e.expression) relatedExpressions.push(`${e.targetId} = ${e.expression}`);
                        if (!visited.has(e.sourceId)) {
                            visited.add(e.sourceId);
                            queueUp.push(e.sourceId);
                        }
                    }
                });
            }
            while (queueDown.length > 0) {
                const cur = queueDown.shift();
                edges.forEach(e => {
                    if (e.sourceId === cur) {
                        activeEdgeKeys.add(e.sourceId + "->" + e.targetId);
                        if (e.expression) relatedExpressions.push(`${e.targetId} = ${e.expression}`);
                        if (!visited.has(e.targetId)) {
                            visited.add(e.targetId);
                            queueDown.push(e.targetId);
                        }
                    }
                });
            }

            const colToTable = new Map();
            (graph.nodes || []).forEach(n => {
                (n.columns || []).forEach(c => colToTable.set(c.id, n.id));
            });
            visited.forEach(cid => {
                activeCols.add(cid);
                const tid = colToTable.get(cid);
                if (tid) {
                    activeTables.add(tid);
                }
            });

            el.inspectorTitle.textContent = `字段血缘链路: ${sel.id}`;
            el.inspectorBody.textContent = relatedExpressions.length > 0
                ? Array.from(new Set(relatedExpressions)).join("   |   ")
                : "该字段暂无直接上下游转换表达式（可能仅用于 WHERE / JOIN 条件）";
            el.inspectorBar.classList.remove("hidden");
        } else {
            // 整表高亮（向上游和下游双向追溯表级血缘）
            const tEdges = graph.tableEdges || [];
            const visitedTables = new Set([sel.id]);
            const qUp = [sel.id];
            const qDown = [sel.id];

            while (qUp.length > 0) {
                const cur = qUp.shift();
                tEdges.forEach(e => {
                    if (e.target === cur && !visitedTables.has(e.source)) {
                        visitedTables.add(e.source);
                        qUp.push(e.source);
                    }
                });
            }
            while (qDown.length > 0) {
                const cur = qDown.shift();
                tEdges.forEach(e => {
                    if (e.source === cur && !visitedTables.has(e.target)) {
                        visitedTables.add(e.target);
                        qDown.push(e.target);
                    }
                });
            }

            visitedTables.forEach(t => activeTables.add(t));
            (graph.columnEdges || []).forEach(e => {
                if (activeTables.has(e.sourceTable) && activeTables.has(e.targetTable)) {
                    activeEdgeKeys.add(e.sourceId + "->" + e.targetId);
                    activeCols.add(e.sourceId);
                    activeCols.add(e.targetId);
                }
            });

            el.inspectorTitle.textContent = `表血缘链路: ${sel.id}`;
            el.inspectorBody.textContent = `关联表数: ${activeTables.size}（${Array.from(activeTables).join(" → ")}）`;
            el.inspectorBar.classList.remove("hidden");
        }

        allCards.forEach(card => {
            const tid = card.getAttribute("data-table-id");
            card.setAttribute("opacity", activeTables.has(tid) ? "1" : "0.22");
        });

        allRows.forEach(row => {
            const cid = row.getAttribute("data-col-id");
            const bg = row.querySelector(".col-row-bg");
            if (activeCols.has(cid)) {
                row.setAttribute("opacity", "1");
                if (bg) bg.setAttribute("fill", cid === sel.id ? "#dbeafe" : "#eff6ff");
            } else {
                row.setAttribute("opacity", "0.35");
                if (bg) bg.setAttribute("fill", "#ffffff");
            }
        });

        allEdges.forEach(edge => {
            let isActive = false;
            if (state.graphMode === "column") {
                const key = edge.getAttribute("data-source-id") + "->" + edge.getAttribute("data-target-id");
                isActive = activeEdgeKeys.has(key);
            } else {
                const st = edge.getAttribute("data-source-table");
                const tt = edge.getAttribute("data-target-table");
                isActive = activeTables.has(st) && activeTables.has(tt);
            }
            edge.setAttribute("opacity", isActive ? "1" : "0.14");
            edge.setAttribute("stroke", isActive ? "#2563eb" : "#94a3b8");
            edge.setAttribute("stroke-width", isActive ? "2.4" : "1.4");
            edge.setAttribute("marker-end", isActive ? "url(#arrow-active)" : "url(#arrow-default)");
        });
    }

    // ===================== 平移、缩放与节点拖拽 =====================

    function initSvgPanZoom() {
        const svg = el.lineageSvg;

        svg.addEventListener("mousedown", e => {
            if (e.button !== 0 || state.dragNode) return;
            state.isPanning = true;
            state.panStart = { x: e.clientX - state.transform.x, y: e.clientY - state.transform.y };
        });

        window.addEventListener("mousemove", e => {
            if (state.dragNode) {
                const pt = clientToSvg(e.clientX, e.clientY);
                const nodeLayout = state.layout.nodes.get(state.dragNode.id);
                if (nodeLayout) {
                    nodeLayout.x = pt.x - state.dragNode.offsetX;
                    nodeLayout.y = pt.y - state.dragNode.offsetY;
                    state.dragNode.onMoved();
                    const card = svg.querySelector(`.table-card[data-table-id="${cssEscape(nodeLayout.data.id)}"]`);
                    if (card) {
                        card.setAttribute("transform", `translate(${nodeLayout.x}, ${nodeLayout.y})`);
                    }
                    const edgesLayer = svg.querySelector("#edgesLayer");
                    if (edgesLayer) {
                        renderEdges(getActiveGraphData(), edgesLayer);
                        updateHighlightAndInspector();
                    }
                }
                return;
            }
            if (!state.isPanning) return;
            state.transform.x = e.clientX - state.panStart.x;
            state.transform.y = e.clientY - state.panStart.y;
            applyTransform();
        });

        window.addEventListener("mouseup", () => {
            state.isPanning = false;
            state.dragNode = null;
        });

        svg.addEventListener("click", () => {
            if (state.selection) {
                state.selection = null;
                updateHighlightAndInspector();
            }
        });

        svg.addEventListener("wheel", e => {
            e.preventDefault();
            const factor = e.deltaY < 0 ? 1.1 : 1 / 1.1;
            const rect = svg.getBoundingClientRect();
            const mx = e.clientX - rect.left;
            const my = e.clientY - rect.top;
            zoomAt(factor, mx, my);
        }, { passive: false });
    }

    function clientToSvg(clientX, clientY) {
        const rect = el.lineageSvg.getBoundingClientRect();
        return {
            x: (clientX - rect.left - state.transform.x) / state.transform.scale,
            y: (clientY - rect.top - state.transform.y) / state.transform.scale
        };
    }

    function zoomBy(factor) {
        const rect = el.lineageSvg.getBoundingClientRect();
        zoomAt(factor, rect.width / 2, rect.height / 2);
    }

    function zoomAt(factor, cx, cy) {
        const nextScale = Math.min(2.5, Math.max(0.25, state.transform.scale * factor));
        const ratio = nextScale / state.transform.scale;
        state.transform.x = cx - (cx - state.transform.x) * ratio;
        state.transform.y = cy - (cy - state.transform.y) * ratio;
        state.transform.scale = nextScale;
        applyTransform();
    }

    function fitView() {
        if (!state.layout || state.layout.nodes.size === 0) return;
        const rect = el.graphContainer.getBoundingClientRect();
        const bounds = computeNodesBounds();
        const pad = 48;
        const availW = Math.max(200, rect.width - pad * 2);
        const availH = Math.max(200, rect.height - pad * 2);
        const scale = Math.min(1.1, Math.min(availW / bounds.width, availH / bounds.height));
        state.transform.scale = Math.max(0.25, scale);
        state.transform.x = (rect.width - bounds.width * state.transform.scale) / 2 - bounds.minX * state.transform.scale;
        state.transform.y = (rect.height - bounds.height * state.transform.scale) / 2 - bounds.minY * state.transform.scale;
        applyTransform();
    }

    function computeNodesBounds() {
        let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity;
        state.layout.nodes.forEach(n => {
            minX = Math.min(minX, n.x);
            minY = Math.min(minY, n.y);
            maxX = Math.max(maxX, n.x + n.width);
            maxY = Math.max(maxY, n.y + n.height);
        });
        if (!isFinite(minX)) {
            return { minX: 0, minY: 0, width: 400, height: 300 };
        }
        return { minX, minY, width: Math.max(100, maxX - minX), height: Math.max(100, maxY - minY) };
    }

    function applyTransform() {
        const vp = el.lineageSvg.querySelector("#svgViewport");
        if (vp) {
            vp.setAttribute("transform", `translate(${state.transform.x}, ${state.transform.y}) scale(${state.transform.scale})`);
        }
        el.zoomLabel.textContent = Math.round(state.transform.scale * 100) + "%";
    }

    // ===================== 导出 PNG / SVG / JSON =====================

    function buildStandaloneSvgString() {
        const bounds = computeNodesBounds();
        const pad = 40;
        const exportW = Math.ceil(bounds.width + pad * 2);
        const exportH = Math.ceil(bounds.height + pad * 2);

        const clone = el.lineageSvg.cloneNode(true);
        clone.setAttribute("xmlns", SVG_NS);
        clone.setAttribute("width", String(exportW));
        clone.setAttribute("height", String(exportH));
        clone.setAttribute("viewBox", `0 0 ${exportW} ${exportH}`);
        clone.classList.remove("hidden");

        // 添加纯白背景
        const bg = svgEl("rect", { x: 0, y: 0, width: exportW, height: exportH, fill: "#ffffff" });
        const vp = clone.querySelector("#svgViewport");
        if (vp) {
            vp.setAttribute("transform", `translate(${pad - bounds.minX}, ${pad - bounds.minY}) scale(1)`);
            clone.insertBefore(bg, vp);
        }

        const serializer = new XMLSerializer();
        return {
            svgString: serializer.serializeToString(clone),
            width: exportW,
            height: exportH
        };
    }

    function exportSvg() {
        if (!state.layout || state.layout.nodes.size === 0) {
            showToast("暂无可导出的血缘图");
            return;
        }
        const { svgString } = buildStandaloneSvgString();
        const blob = new Blob([svgString], { type: "image/svg+xml;charset=utf-8" });
        triggerDownload(blob, buildExportFilename("svg"));
        showToast("已导出 SVG 矢量血缘图");
    }

    function exportPng() {
        if (!state.layout || state.layout.nodes.size === 0) {
            showToast("暂无可导出的血缘图");
            return;
        }
        const { svgString, width, height } = buildStandaloneSvgString();
        const scale = 2; // 2x 高清导出
        const canvas = document.createElement("canvas");
        canvas.width = width * scale;
        canvas.height = height * scale;
        const ctx = canvas.getContext("2d");

        const img = new Image();
        const svgBlob = new Blob([svgString], { type: "image/svg+xml;charset=utf-8" });
        const url = URL.createObjectURL(svgBlob);

        img.onload = () => {
            ctx.fillStyle = "#ffffff";
            ctx.fillRect(0, 0, canvas.width, canvas.height);
            ctx.scale(scale, scale);
            ctx.drawImage(img, 0, 0, width, height);
            URL.revokeObjectURL(url);

            canvas.toBlob(pngBlob => {
                if (pngBlob) {
                    triggerDownload(pngBlob, buildExportFilename("png"));
                    showToast("已导出高清 PNG 血缘图");
                } else {
                    showToast("导出 PNG 失败");
                }
            }, "image/png");
        };
        img.onerror = () => {
            URL.revokeObjectURL(url);
            showToast("PNG 渲染失败，请尝试导出 SVG");
        };
        img.src = url;
    }

    function exportJson() {
        if (!state.lastResponse) {
            showToast("暂无可导出的解析结果");
            return;
        }
        const jsonStr = JSON.stringify(state.lastResponse, null, 2);
        const blob = new Blob([jsonStr], { type: "application/json;charset=utf-8" });
        triggerDownload(blob, buildExportFilename("json"));
        showToast("已导出 JSON 解析结果");
    }

    async function copyJson() {
        if (!state.lastResponse) return;
        const text = JSON.stringify(state.lastResponse, null, 2);
        try {
            await navigator.clipboard.writeText(text);
            showToast("已复制 JSON 到剪贴板");
        } catch (e) {
            showToast("复制失败，请手动复制");
        }
    }

    function buildExportFilename(ext) {
        const engine = (state.lastResponse && state.lastResponse.engine) || "sql";
        const ts = new Date().toISOString().replace(/[:.T-]/g, "").slice(0, 14);
        return `lineage-${engine.toLowerCase()}-${ts}.${ext}`;
    }

    function triggerDownload(blob, filename) {
        const url = URL.createObjectURL(blob);
        const a = document.createElement("a");
        a.href = url;
        a.download = filename;
        document.body.appendChild(a);
        a.click();
        a.remove();
        setTimeout(() => URL.revokeObjectURL(url), 1000);
    }

    // ===================== 明细表格与 JSON 视图 =====================

    function renderDetailTables() {
        const stmts = getActiveStatements();

        // 1. 字段血缘明细
        const colRows = [];
        let idx = 1;
        stmts.forEach(s => {
            const cls = (s.lineage && s.lineage.columnLineages) || [];
            cls.forEach(cl => {
                const target = cl.targetColumn ? cl.targetColumn.fullColumnName : "";
                const sources = (cl.sourceColumns || []).map(c => `<span class="code-chip">${escapeHtml(c.fullColumnName)}</span>`).join("");
                const expr = cl.expression ? `<span class="code-chip">${escapeHtml(cl.expression)}</span>` : "-";
                colRows.push(`<tr>
                    <td>${idx++}</td>
                    <td><span class="code-chip">${escapeHtml(target)}</span></td>
                    <td>${sources || '<span style="color:#94a3b8">常量/无上游字段</span>'}</td>
                    <td>${expr}</td>
                </tr>`);
            });
        });
        el.columnsTableBody.innerHTML = colRows.length
            ? colRows.join("")
            : '<tr><td colspan="4" style="text-align:center;color:#94a3b8;padding:24px;">暂无字段血缘数据</td></tr>';

        // 2. 关联与过滤条件
        const condRows = [];
        stmts.forEach(s => {
            const conds = (s.lineage && s.lineage.conditionColumns) || [];
            conds.forEach(cc => {
                const type = cc.conditionType || "CONDITION";
                const cols = (cc.columns || []).map(c => `<span class="code-chip">${escapeHtml(c.fullColumnName)}</span>`).join("");
                condRows.push(`<tr>
                    <td><span class="badge badge-${escapeHtml(type)}">${escapeHtml(type)}</span></td>
                    <td><span class="code-chip">${escapeHtml(cc.expression || "")}</span></td>
                    <td>${cols || "-"}</td>
                </tr>`);
            });
        });
        el.conditionsTableBody.innerHTML = condRows.length
            ? condRows.join("")
            : '<tr><td colspan="3" style="text-align:center;color:#94a3b8;padding:24px;">暂无关联或过滤条件</td></tr>';

        // 3. 物理表清单
        const tableRows = [];
        let tIdx = 1;
        stmts.forEach(s => {
            const tables = (s.lineage && s.lineage.tables) || [];
            tables.forEach(t => {
                tableRows.push(`<tr>
                    <td>${tIdx++}</td>
                    <td><span class="code-chip">${escapeHtml(t.fullTableName || "")}</span></td>
                    <td>${escapeHtml(t.catalog || "-")}</td>
                    <td>${escapeHtml(t.database || "-")}</td>
                    <td>${escapeHtml(t.table || "-")}</td>
                    <td>${escapeHtml(t.alias || "-")}</td>
                    <td><span class="badge">${escapeHtml(t.operatorType || "")}</span></td>
                </tr>`);
            });
        });
        el.tablesTableBody.innerHTML = tableRows.length
            ? tableRows.join("")
            : '<tr><td colspan="7" style="text-align:center;color:#94a3b8;padding:24px;">暂无物理表数据</td></tr>';
    }

    function renderJsonView() {
        if (!state.lastResponse) {
            el.jsonPreview.textContent = "";
            return;
        }
        el.jsonPreview.textContent = JSON.stringify(state.lastResponse, null, 2);
    }

    // ===================== 工具函数 =====================

    function svgEl(tag, attrs) {
        const node = document.createElementNS(SVG_NS, tag);
        if (attrs) {
            Object.keys(attrs).forEach(k => node.setAttribute(k, String(attrs[k])));
        }
        return node;
    }

    function truncateText(text, maxChars) {
        if (!text) return "";
        if (text.length <= maxChars || maxChars < 4) return text;
        return text.slice(0, maxChars - 1) + "…";
    }

    function escapeHtml(str) {
        return String(str || "")
            .replace(/&/g, "&amp;")
            .replace(/</g, "&lt;")
            .replace(/>/g, "&gt;")
            .replace(/"/g, "&quot;");
    }

    function cssEscape(str) {
        return String(str).replace(/["\\]/g, "\\$&");
    }

    let toastTimer = null;
    function showToast(msg) {
        el.toast.textContent = msg;
        el.toast.classList.remove("hidden");
        clearTimeout(toastTimer);
        toastTimer = setTimeout(() => el.toast.classList.add("hidden"), 2400);
    }

    document.addEventListener("DOMContentLoaded", init);
})();
