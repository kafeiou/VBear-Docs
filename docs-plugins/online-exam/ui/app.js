(() => {
  const pathMatch = window.location.pathname.match(/^(.*\/plugin\/[^/]+)\/assets\//);
  const ACTION_BASE = pathMatch ? `${pathMatch[1]}/action` : '../../action';
  const appRootMatch = window.location.pathname.match(/^(.*)\/api\/plugin\/[^/]+\/assets\//);
  const APP_ROOT = appRootMatch ? (appRootMatch[1] || '') : '';
  const urlParams = new URLSearchParams(window.location.search);
  const currentLang = urlParams.get('lang') || 'zh_TW';

  function applyTheme(isDark) {
    document.documentElement.classList.toggle('dark-mode', Boolean(isDark));
    document.documentElement.style.colorScheme = isDark ? 'dark' : 'light';
  }
  function detectInitialTheme() {
    if (urlParams.get('theme') === 'dark') return true;
    if (urlParams.get('theme') === 'light') return false;
    try {
      if (window.parent && window.parent !== window && window.parent.document) {
        return window.parent.document.documentElement.classList.contains('dark-mode');
      }
    } catch (e) {}
    try {
      return localStorage.getItem('fbv-dark-mode') === 'true';
    } catch (e) {
      return false;
    }
  }
  applyTheme(detectInitialTheme());
  window.addEventListener('message', (ev) => {
    if (ev.origin !== window.location.origin) return;
    if (ev.data && ev.data.type === 'fbv-theme') {
      applyTheme(Boolean(ev.data.dark));
    }
  });
  window.addEventListener('storage', (ev) => {
    if (ev.key === 'fbv-dark-mode') {
      applyTheme(ev.newValue === 'true');
    }
  });

  function buildDocumentViewUrl(docId) {
    return `${APP_ROOT}/#/document/view/${encodeURIComponent(docId)}`;
  }

  function renderRefDocsLinksHtml(docs, labelKey) {
    if (!Array.isArray(docs) || !docs.length) return '';
    const links = docs.map(d =>
      `<a class="ref-doc-link" href="${buildDocumentViewUrl(d.id)}" target="_blank" rel="noopener">📄 ${escapeHtml(d.title || d.id)}</a>`
    ).join('');
    return `<div class="ref-docs-box"><span>${escapeHtml(t(labelKey))}</span>${links}</div>`;
  }

  let i18nDict = {};
  let fallbackDict = {};
  let state = {
    isTopAdmin: false,
    isTeacher: false,
    user: null,
    teacherGroups: [],
    exams: [],
    attempts: [],
    availableRefDocs: [],
    selectedCreateRefDocIds: new Set(),
    currentExam: null,
    currentAttempt: null
  };

  const savedMyExamsView = (function() {
    try { return localStorage.getItem('onlineExamMyExamsView') === 'card' ? 'card' : 'list'; } catch (e) { return 'list'; }
  })();
  const myExamsState = { q: '', examStatus: 'enabled', status: 'not_taken', sort: 'updated_desc', colSort: '', colAsc: true, view: savedMyExamsView, page: 1, limit: 10 };
  const scoresState = {
    q: '',
    completion: 'completed',
    examStatus: 'all',
    owner: '',
    preset: 'all',
    sort: 'submitted_at',
    asc: false,
    page: 1,
    limit: 10
  };
  const manageExamsState = { q: '', status: 'enabled', sort: 'updated_at', asc: false, page: 1, limit: 10 };
  let runnerReturnTab = 'exams';

  function getExamStatus(exam) {
    if (exam && (exam.status === 'enabled' || exam.status === 'disabled' || exam.status === 'voided')) {
      return exam.status;
    }
    return (exam && exam.enabled === false) ? 'disabled' : 'enabled';
  }

  function getExamStatusBadgeClass(status) {
    if (status === 'enabled') return 'success';
    if (status === 'voided') return 'danger';
    return 'warning';
  }

  function getExamStatusLabel(status) {
    if (status === 'enabled') return t('manage.status_enabled');
    if (status === 'voided') return t('manage.status_voided');
    return t('manage.status_disabled');
  }

  function getExamStatusOrder(status) {
    if (status === 'enabled') return 0;
    if (status === 'disabled') return 1;
    return 2;
  }

  function compareStr(a, b) {
    return String(a || '').localeCompare(String(b || ''), undefined, { numeric: true, sensitivity: 'base' });
  }

  function updateTableSortIndicators(tableName, st) {
    document.querySelectorAll(`[data-sort-ind^="${tableName}:"]`).forEach(el => {
      const col = el.getAttribute('data-sort-ind').split(':')[1];
      el.textContent = st.sort === col ? (st.asc ? '▲' : '▼') : '';
    });
  }

  function updateListPagination(prefix, st, total) {
    const totalPages = Math.max(1, Math.ceil(total / st.limit));
    if (st.page > totalPages) st.page = totalPages;
    if (st.page < 1) st.page = 1;
    const infoEl = document.getElementById(`${prefix}PageInfo`);
    const prevBtn = document.getElementById(`${prefix}Prev`);
    const nextBtn = document.getElementById(`${prefix}Next`);
    if (infoEl) {
      infoEl.textContent = t('manage.page_info', { page: st.page, pages: totalPages, total });
    }
    if (prevBtn) prevBtn.disabled = st.page <= 1;
    if (nextBtn) nextBtn.disabled = st.page >= totalPages;
  }

  function setCreateExamPanelExpanded(expanded) {
    const panel = document.getElementById('createExamPanel');
    const btn = document.getElementById('toggleCreateExamBtn');
    if (panel) panel.classList.toggle('hidden', !expanded);
    if (btn) {
      btn.setAttribute('data-i18n', expanded ? 'manage.btn_collapse_create' : 'manage.btn_create_exam');
      btn.textContent = t(expanded ? 'manage.btn_collapse_create' : 'manage.btn_create_exam');
    }
    if (expanded && panel) {
      panel.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }
  }

  function resolveKey(obj, keyPath) {
    return keyPath.split('.').reduce((acc, k) => (acc && acc[k] !== undefined ? acc[k] : undefined), obj);
  }

  function t(key, params = {}) {
    let str = resolveKey(i18nDict, key);
    if (str === undefined) {
      str = resolveKey(fallbackDict, key);
    }
    if (typeof str !== 'string') {
      return key;
    }
    return str.replace(/\{\{(\w+)\}\}/g, (_, k) => (params[k] !== undefined ? params[k] : ''));
  }

  async function loadLocales() {
    try {
      const enRes = await fetch('../locale/en.json', { credentials: 'same-origin' });
      if (enRes.ok) fallbackDict = await enRes.json();
    } catch (e) {}
    if (currentLang === 'en') {
      i18nDict = fallbackDict;
    } else {
      try {
        const langRes = await fetch(`../locale/${encodeURIComponent(currentLang)}.json`, { credentials: 'same-origin' });
        i18nDict = langRes.ok ? await langRes.json() : fallbackDict;
      } catch (e) {
        i18nDict = fallbackDict;
      }
    }
    document.querySelectorAll('[data-i18n]').forEach(el => {
      el.textContent = t(el.getAttribute('data-i18n'));
    });
    document.querySelectorAll('[data-i18n-placeholder]').forEach(el => {
      el.setAttribute('placeholder', t(el.getAttribute('data-i18n-placeholder')));
    });
  }

  function formatApiError(data, status, statusText) {
    if (data && data.type) {
      const mapped = resolveKey(i18nDict, `error.${data.type}`) || resolveKey(fallbackDict, `error.${data.type}`);
      if (typeof mapped === 'string') {
        return t(`error.${data.type}`, data);
      }
    }
    return (data && (data.message || data.type)) || `HTTP ${status} (${statusText || t('error.default')})`;
  }

  async function api(action, options = {}) {
    const headers = { ...(options.headers || {}) };
    if (options.body && !headers['Content-Type']) {
      headers['Content-Type'] = 'application/json';
    }
    const res = await fetch(`${ACTION_BASE}/${action}`, {
      credentials: 'same-origin',
      ...options,
      headers
    });
    const text = await res.text();
    let data = {};
    try {
      data = text ? JSON.parse(text) : {};
    } catch (e) {
      data = {};
    }
    if (!res.ok) {
      const err = new Error(formatApiError(data, res.status, res.statusText));
      err.status = res.status;
      err.data = data;
      throw err;
    }
    return data;
  }

  function showAlert(msg, type = 'info') {
    const box = document.getElementById('alertBox');
    box.textContent = msg;
    box.className = `alert ${type}`;
    box.classList.remove('hidden');
    setTimeout(() => box.classList.add('hidden'), 5000);
  }

  function switchTab(tabName) {
    document.querySelectorAll('.tab-btn').forEach(btn => {
      btn.classList.toggle('active', btn.dataset.tab === tabName);
    });
    document.querySelectorAll('.tab-panel').forEach(panel => {
      panel.classList.toggle('active', panel.id === `tab-${tabName}`);
    });
  }

  function initDefaultDateRange() {
    const fromEl = document.getElementById('summaryFromDate');
    const toEl = document.getElementById('summaryToDate');
    if (fromEl) fromEl.value = '';
    if (toEl) toEl.value = '';
  }

  document.querySelectorAll('.tab-btn').forEach(btn => {
    btn.addEventListener('click', () => {
      switchTab(btn.dataset.tab);
      if (btn.dataset.tab === 'scores') {
        loadScores();
      } else if (btn.dataset.tab === 'exams' || btn.dataset.tab === 'manage') {
        loadExams();
        if (btn.dataset.tab === 'manage' && (state.isTeacher || state.isTopAdmin)) {
          loadCreateRefDocs();
        }
      }
    });
  });

  document.getElementById('backToListBtn').addEventListener('click', () => {
    const targetTab = runnerReturnTab === 'scores' ? 'scores' : 'exams';
    switchTab(targetTab);
    if (targetTab === 'scores') {
      loadScores();
    } else {
      loadExams();
    }
  });

  async function init() {
    await loadLocales();
    initDefaultDateRange();
    try {
      const info = await api('info');
      state.isTopAdmin = !!info.is_top_admin;
      state.isTeacher = !!info.is_teacher;
      state.user = info;
      state.teacherGroups = info.teacher_groups || [];

      const roleSuffix = state.isTopAdmin ? t('header.admin_suffix') : (state.isTeacher ? t('header.teacher_suffix') : '');
      document.getElementById('userBadge').textContent = `${info.display_name || info.username}${roleSuffix}`;

      if (state.isTeacher || state.isTopAdmin) {
        document.querySelectorAll('.teacher-only').forEach(el => el.classList.remove('hidden'));
      }
      if (state.isTopAdmin) {
        document.querySelectorAll('.top-admin-only').forEach(el => el.classList.remove('hidden'));
      }

      if (state.teacherGroups.length > 0) {
        const groupSelect = document.getElementById('examOwnerGroupId');
        groupSelect.innerHTML = '';
        state.teacherGroups.forEach(g => {
          const opt = document.createElement('option');
          opt.value = g.id;
          opt.textContent = g.description ? `${g.name} (${g.description})` : g.name;
          groupSelect.appendChild(opt);
        });
        if (state.teacherGroups.length > 1) {
          document.getElementById('ownerGroupRow').classList.remove('hidden');
        }
        await loadCreateRefDocs();
      }

      await loadExams();
    } catch (e) {
      document.getElementById('userBadge').textContent = t('header.load_failed');
      showAlert(e.message, 'error');
    }
  }

  async function loadExams() {
    const data = await api(`exams?lang=${encodeURIComponent(currentLang)}`);
    state.exams = data.exams || [];
    renderMyExams();
    renderScoresOwnerFilter();
    renderSummaryExamFilter();
    if (state.isTeacher || state.isTopAdmin) {
      renderManageExams();
    }
  }

  function formatVersionTag(ver) {
    const v = String(ver || '').trim();
    if (!v || v === '-') return '';
    return /^(v|rev)/i.test(v) ? v : `v${v}`;
  }

  function formatCodeVersion(code, ver) {
    const c = String(code || '').trim();
    const v = formatVersionTag(ver);
    return v ? `${c} ${v}`.trim() : c;
  }

  function resolveOwnerLabel(item, linkedExam) {
    const direct = String((item && (item.owner_label || item.owner_username)) || '').trim();
    if (direct) return direct;
    if (linkedExam) {
      return String(linkedExam.owner_label || linkedExam.owner_username || '').trim();
    }
    return '';
  }

  function renderScoresOwnerFilter() {
    const select = document.getElementById('scoresOwnerFilter');
    if (!select) return;
    const prev = scoresState.owner || select.value || '';
    const owners = new Set();
    const examById = new Map(state.exams.map(e => [e.id, e]));
    state.exams.forEach(exam => {
      const lbl = resolveOwnerLabel(exam, null);
      if (lbl) owners.add(lbl);
    });
    state.attempts.forEach(att => {
      const lbl = resolveOwnerLabel(att, examById.get(att.exam_id));
      if (lbl) owners.add(lbl);
    });
    const sorted = Array.from(owners).sort(compareStr);
    select.innerHTML = `<option value="">${escapeHtml(t('scores.all_owners'))}</option>`;
    sorted.forEach(lbl => {
      const opt = document.createElement('option');
      opt.value = lbl;
      opt.textContent = lbl;
      select.appendChild(opt);
    });
    if (prev && owners.has(prev)) {
      select.value = prev;
      scoresState.owner = prev;
    } else {
      select.value = '';
      scoresState.owner = '';
    }
  }

  function renderSummaryExamFilter() {
    const select = document.getElementById('summaryExamId');
    if (!select) return;
    const prev = select.value;
    const examMap = new Map();
    state.exams.forEach(exam => {
      examMap.set(exam.id, {
        id: exam.id,
        exam_code: exam.exam_code || '',
        exam_version: exam.exam_version || '',
        title: exam.title || '',
        status: getExamStatus(exam),
        owner_label: resolveOwnerLabel(exam, null)
      });
    });
    state.attempts.forEach(att => {
      if (!examMap.has(att.exam_id)) {
        examMap.set(att.exam_id, {
          id: att.exam_id,
          exam_code: att.exam_code || '',
          exam_version: att.exam_version || '',
          title: att.exam_title || '',
          status: att.exam_status || 'deleted',
          owner_label: resolveOwnerLabel(att, null)
        });
      }
    });

    const filteredExams = Array.from(examMap.values())
      .filter(exam => {
        if (scoresState.examStatus !== 'all' && exam.status !== scoresState.examStatus) {
          return false;
        }
        if (scoresState.owner && exam.owner_label !== scoresState.owner) {
          return false;
        }
        return true;
      })
      .sort((a, b) => compareStr(`${a.exam_code} ${a.exam_version} ${a.title}`, `${b.exam_code} ${b.exam_version} ${b.title}`));

    select.innerHTML = `<option value="">${escapeHtml(t('scores.all_exams'))}</option>`;
    const validIds = new Set();
    filteredExams.forEach(exam => {
      validIds.add(exam.id);
      const opt = document.createElement('option');
      opt.value = exam.id;
      opt.textContent = `${formatCodeVersion(exam.exam_code, exam.exam_version)} - ${exam.title}`;
      select.appendChild(opt);
    });
    select.value = (prev && validIds.has(prev)) ? prev : '';
  }

  function syncMyExamsViewButtons() {
    const grid = document.getElementById('examGrid');
    const listWrap = document.getElementById('examListWrap');
    const listBtn = document.getElementById('myExamsViewListBtn');
    const cardBtn = document.getElementById('myExamsViewCardBtn');
    const isCard = myExamsState.view === 'card';
    if (grid) grid.classList.toggle('hidden', !isCard);
    if (listWrap) listWrap.classList.toggle('hidden', isCard);
    if (listBtn) listBtn.classList.toggle('active', !isCard);
    if (cardBtn) cardBtn.classList.toggle('active', isCard);
  }

  function renderMyExams() {
    syncMyExamsViewButtons();
    const grid = document.getElementById('examGrid');
    const tbody = document.getElementById('examListTableBody');
    if (grid) grid.innerHTML = '';
    if (tbody) tbody.innerHTML = '';

    const q = myExamsState.q.trim().toLowerCase();
    let takeableExams = state.exams.filter(exam => exam.has_take_access || exam.can_take || exam.my_attempt);
    if (myExamsState.examStatus !== 'all') {
      takeableExams = takeableExams.filter(exam => getExamStatus(exam) === myExamsState.examStatus);
    }
    if (myExamsState.status === 'taken') {
      takeableExams = takeableExams.filter(exam => !!exam.my_attempt);
    } else if (myExamsState.status === 'not_taken') {
      takeableExams = takeableExams.filter(exam => !exam.my_attempt);
    }
    if (q) {
      takeableExams = takeableExams.filter(exam =>
        `${exam.title || ''} ${exam.exam_code || ''} ${exam.exam_version || ''} ${exam.owner_label || ''}`.toLowerCase().includes(q)
      );
    }
    updateTableSortIndicators('myexams', { sort: myExamsState.colSort, asc: myExamsState.colAsc });
    takeableExams = takeableExams.slice().sort((a, b) => {
      if (myExamsState.colSort) {
        let cmp = 0;
        switch (myExamsState.colSort) {
          case 'exam_code':
            cmp = compareStr(`${a.exam_code || ''} ${a.exam_version || ''}`, `${b.exam_code || ''} ${b.exam_version || ''}`);
            break;
          case 'title':
            cmp = compareStr(a.title, b.title);
            break;
          case 'owner_label':
            cmp = compareStr(a.owner_label, b.owner_label);
            break;
          case 'question_count':
            cmp = (Number(a.question_count) || 0) - (Number(b.question_count) || 0);
            if (cmp === 0) cmp = (Number(a.total_score) || 0) - (Number(b.total_score) || 0);
            break;
          case 'status':
            cmp = getExamStatusOrder(getExamStatus(a)) - getExamStatusOrder(getExamStatus(b));
            break;
          case 'score': {
            const sa = a.my_attempt ? Number(a.my_attempt.score) : -1;
            const sb = b.my_attempt ? Number(b.my_attempt.score) : -1;
            cmp = sa - sb;
            break;
          }
          default:
            cmp = (a.updated_at || 0) - (b.updated_at || 0);
        }
        return myExamsState.colAsc ? cmp : -cmp;
      }
      const statusDiff = getExamStatusOrder(getExamStatus(a)) - getExamStatusOrder(getExamStatus(b));
      if (statusDiff !== 0) return statusDiff;
      const attemptDiff = (a.my_attempt ? 1 : 0) - (b.my_attempt ? 1 : 0);
      if (attemptDiff !== 0) return attemptDiff;
      if (myExamsState.sort === 'title_asc') {
        return compareStr(a.title, b.title);
      }
      if (myExamsState.sort === 'code_asc') {
        return compareStr(`${a.exam_code || ''} ${a.exam_version || ''}`, `${b.exam_code || ''} ${b.exam_version || ''}`);
      }
      return (b.updated_at || 0) - (a.updated_at || 0);
    });

    const total = takeableExams.length;
    updateListPagination('myExams', myExamsState, total);
    if (!total) {
      if (myExamsState.view === 'card') {
        if (grid) grid.innerHTML = `<div class="panel-card">${escapeHtml(t('exams.empty'))}</div>`;
      } else {
        if (tbody) tbody.innerHTML = `<tr><td colspan="6">${escapeHtml(t('exams.empty'))}</td></tr>`;
      }
      return;
    }

    const start = (myExamsState.page - 1) * myExamsState.limit;
    const pageItems = takeableExams.slice(start, start + myExamsState.limit);

    if (myExamsState.view === 'card') {
      pageItems.forEach(exam => {
        const card = document.createElement('div');
        card.className = 'exam-card';
        const attempt = exam.my_attempt;
        const examStatus = getExamStatus(exam);
        const isEnabled = examStatus === 'enabled';
        const canTake = isEnabled && exam.can_take && (!attempt || exam.retake_allowed);
        const totalScore = exam.total_score || 100;
        const takeLabel = canTake ? (attempt ? t('exams.retake_exam') : t('exams.start_exam')) : t('exams.view_result');
        const refDocsHtml = renderRefDocsLinksHtml(exam.reference_documents, 'exams.ref_docs_label');
        card.innerHTML = `
          <h3>${escapeHtml(exam.title)}</h3>
          <div class="meta-row">
            <span class="badge ${getExamStatusBadgeClass(examStatus)}" title="${escapeHtml(getExamStatusLabel(examStatus))}">${escapeHtml(formatCodeVersion(exam.exam_code, exam.exam_version))}</span>
            <span class="badge">${escapeHtml(exam.owner_label || '')}</span>
            <span class="badge">${escapeHtml(t('exams.questions_total', { count: exam.question_count, score: totalScore }))}</span>
            <span class="badge ${exam.retake_allowed ? 'success' : ''}">${escapeHtml(exam.retake_allowed ? t('exams.retake_allowed') : t('exams.single_attempt'))}</span>
          </div>
          ${refDocsHtml}
          ${attempt ? `<p>${escapeHtml(t('exams.latest_score'))} <strong>${attempt.score} / ${attempt.max_score}</strong></p>` : `<p class="subtitle">${escapeHtml(t('exams.not_taken'))}</p>`}
          <div class="card-actions">
            ${(isEnabled && exam.can_take) || attempt ? `<button class="btn btn-primary btn-take">${escapeHtml(takeLabel)}</button>` : ''}
            ${attempt ? `<a class="btn btn-secondary" href="${ACTION_BASE}/export_attempt_pdf?examId=${encodeURIComponent(exam.id)}&lang=${encodeURIComponent(currentLang)}" target="_blank">${escapeHtml(t('exams.attempt_pdf'))}</a>` : ''}
          </div>
        `;
        const takeBtn = card.querySelector('.btn-take');
        if (takeBtn) {
          takeBtn.addEventListener('click', () => openExam(exam.id));
        }
        grid.appendChild(card);
      });
    } else if (tbody) {
      pageItems.forEach(exam => {
        const tr = document.createElement('tr');
        const attempt = exam.my_attempt;
        const examStatus = getExamStatus(exam);
        const isEnabled = examStatus === 'enabled';
        const canTake = isEnabled && exam.can_take && (!attempt || exam.retake_allowed);
        const totalScore = exam.total_score || 100;
        const takeLabel = canTake ? (attempt ? t('exams.retake_exam') : t('exams.start_exam')) : t('exams.view_result');
        const refDocsBadges = Array.isArray(exam.reference_documents) && exam.reference_documents.length
          ? `<div style="margin-top:4px; display:flex; flex-wrap:wrap; gap:4px;">` +
            exam.reference_documents.map(d => `<a class="ref-doc-link" href="${buildDocumentViewUrl(d.id)}" target="_blank" rel="noopener">📄 ${escapeHtml(d.title || d.id)}</a>`).join('') +
            `</div>`
          : '';
        const canOpen = (isEnabled && exam.can_take) || Boolean(attempt);
        const titleHtml = canOpen
          ? `<button type="button" class="exam-title-link btn-open-title">${escapeHtml(exam.title)}</button>`
          : `<strong>${escapeHtml(exam.title)}</strong>`;
        tr.innerHTML = `
          <td class="col-code"><span class="badge ${getExamStatusBadgeClass(examStatus)}" title="${escapeHtml(getExamStatusLabel(examStatus))}">${escapeHtml(formatCodeVersion(exam.exam_code, exam.exam_version))}</span></td>
          <td class="col-title col-title-compact">${titleHtml}${refDocsBadges}</td>
          <td class="col-compact">
            <div class="row-actions">
              ${canOpen ? `<button type="button" class="btn btn-primary btn-sm btn-take">${escapeHtml(takeLabel)}</button>` : ''}
              ${attempt ? `<a class="btn btn-secondary btn-sm" href="${ACTION_BASE}/export_attempt_pdf?examId=${encodeURIComponent(exam.id)}&lang=${encodeURIComponent(currentLang)}" target="_blank">${escapeHtml(t('exams.attempt_pdf'))}</a>` : ''}
            </div>
          </td>
          <td class="col-compact"><span class="badge">${escapeHtml(exam.owner_label || '')}</span></td>
          <td class="col-compact">${escapeHtml(t('manage.q_score_val', { count: exam.question_count, score: totalScore }))}</td>
          <td class="col-trailing">${attempt ? `<strong>${attempt.score} / ${attempt.max_score}</strong>` : `<span class="subtitle">${escapeHtml(t('exams.not_taken'))}</span>`}</td>
        `;
        const takeBtn = tr.querySelector('.btn-take');
        if (takeBtn) {
          takeBtn.addEventListener('click', () => openExam(exam.id));
        }
        const titleBtn = tr.querySelector('.btn-open-title');
        if (titleBtn) {
          titleBtn.addEventListener('click', () => openExam(exam.id));
        }
        tbody.appendChild(tr);
      });
    }
  }

  function renderManageExams() {
    const tbody = document.getElementById('manageExamsTableBody');
    if (!tbody) return;
    updateTableSortIndicators('manage', manageExamsState);
    tbody.innerHTML = '';
    const q = manageExamsState.q.trim().toLowerCase();
    let managedExams = state.exams.filter(exam => exam.can_manage);
    if (manageExamsState.status !== 'all') {
      managedExams = managedExams.filter(exam => getExamStatus(exam) === manageExamsState.status);
    }
    if (q) {
      managedExams = managedExams.filter(exam =>
        `${exam.exam_code || ''} ${exam.exam_version || ''} ${exam.title || ''} ${exam.owner_label || ''}`.toLowerCase().includes(q)
      );
    }

    const dir = manageExamsState.asc ? 1 : -1;
    managedExams = managedExams.slice().sort((a, b) => {
      switch (manageExamsState.sort) {
        case 'exam_code':
          return dir * compareStr(`${a.exam_code || ''} ${a.exam_version || ''}`, `${b.exam_code || ''} ${b.exam_version || ''}`);
        case 'title':
          return dir * compareStr(a.title, b.title);
        case 'owner_label':
          return dir * compareStr(a.owner_label, b.owner_label);
        case 'question_count':
          return dir * ((a.question_count || 0) - (b.question_count || 0));
        case 'enabled':
          return dir * (getExamStatusOrder(getExamStatus(a)) - getExamStatusOrder(getExamStatus(b)));
        case 'attempt_count':
          return dir * ((a.attempt_count || 0) - (b.attempt_count || 0));
        case 'updated_at':
        default:
          return dir * ((a.updated_at || 0) - (b.updated_at || 0));
      }
    });

    const total = managedExams.length;
    updateListPagination('manageExams', manageExamsState, total);
    if (!total) {
      tbody.innerHTML = `<tr><td colspan="7">${escapeHtml(t('manage.empty'))}</td></tr>`;
      return;
    }

    const start = (manageExamsState.page - 1) * manageExamsState.limit;
    const pageItems = managedExams.slice(start, start + manageExamsState.limit);

    pageItems.forEach(exam => {
      const tr = document.createElement('tr');
      const totalScore = exam.total_score || 100;
      const attemptCount = exam.attempt_count || 0;
      const examStatus = getExamStatus(exam);
      const refDocsBadges = Array.isArray(exam.reference_documents) && exam.reference_documents.length
        ? `<div style="margin-top:4px; display:flex; flex-wrap:wrap; gap:4px;">` +
          exam.reference_documents.map(d => `<a class="ref-doc-link" href="${buildDocumentViewUrl(d.id)}" target="_blank" rel="noopener">📄 ${escapeHtml(d.title || d.id)}</a>`).join('') +
          `</div>`
        : '';
      tr.innerHTML = `
        <td class="col-code"><span class="badge ${getExamStatusBadgeClass(examStatus)}" title="${escapeHtml(getExamStatusLabel(examStatus))}">${escapeHtml(formatCodeVersion(exam.exam_code, exam.exam_version))}</span></td>
        <td class="col-title col-title-compact"><strong>${escapeHtml(exam.title)}</strong>${refDocsBadges}</td>
        <td class="col-compact">
          <div class="row-actions">
            <a class="btn btn-secondary btn-sm" href="${ACTION_BASE}/export_blank_pdf?examId=${encodeURIComponent(exam.id)}&lang=${encodeURIComponent(currentLang)}" target="_blank">${escapeHtml(t('manage.btn_blank_pdf'))}</a>
            <button type="button" class="btn btn-secondary btn-sm btn-ref-docs">${escapeHtml(t('manage.btn_ref_docs'))}</button>
            <button type="button" class="btn btn-secondary btn-sm btn-acl">${escapeHtml(t('manage.btn_acl'))}</button>
            <select class="status-select btn-status-select" aria-label="${escapeHtml(t('manage.col_status'))}">
              <option value="enabled" ${examStatus === 'enabled' ? 'selected' : ''}>${escapeHtml(t('manage.status_enabled'))}</option>
              <option value="disabled" ${examStatus === 'disabled' ? 'selected' : ''}>${escapeHtml(t('manage.status_disabled'))}</option>
              <option value="voided" ${examStatus === 'voided' ? 'selected' : ''}>${escapeHtml(t('manage.status_voided'))}</option>
            </select>
            <button type="button" class="btn btn-danger btn-sm btn-del">${escapeHtml(t('manage.btn_delete'))}</button>
          </div>
        </td>
        <td class="col-compact"><span class="badge">${escapeHtml(exam.owner_label || '')}</span></td>
        <td class="col-compact">${escapeHtml(t('manage.q_score_val', { count: exam.question_count, score: totalScore }))}</td>
        <td class="col-compact">${escapeHtml(t('manage.attempts_val', { count: attemptCount }))}</td>
        <td class="col-trailing">${escapeHtml(formatDocDate(exam.updated_at))}</td>
      `;
      tr.querySelector('.btn-ref-docs').addEventListener('click', () => openRefDocsModal(exam));
      tr.querySelector('.btn-acl').addEventListener('click', () => openAclModal(exam));
      const statusSel = tr.querySelector('.btn-status-select');
      statusSel.addEventListener('change', async () => {
        const nextStatus = statusSel.value;
        try {
          await api('toggle_exam', { method: 'POST', body: JSON.stringify({ id: exam.id, status: nextStatus }) });
          const msgKey = nextStatus === 'enabled' ? 'manage.enabled_success'
            : (nextStatus === 'voided' ? 'manage.voided_success' : 'manage.disabled_success');
          showAlert(t(msgKey), 'success');
          await loadExams();
        } catch (err) {
          statusSel.value = examStatus;
          showAlert(err.message, 'error');
        }
      });
      tr.querySelector('.btn-del').addEventListener('click', async () => {
        if (!confirm(t('manage.confirm_delete', { title: exam.title }))) return;
        try {
          await api('delete_exam', { method: 'POST', body: JSON.stringify({ id: exam.id, force: false }) });
          showAlert(t('manage.deleted_success'), 'success');
          await loadExams();
        } catch (err) {
          if (err.data && err.data.type === 'ExamHasAttempts') {
            if (confirm(err.message)) {
              await api('delete_exam', { method: 'POST', body: JSON.stringify({ id: exam.id, force: true }) });
              showAlert(t('manage.deleted_keep_scores'), 'success');
              await loadExams();
            }
          } else {
            showAlert(err.message, 'error');
          }
        }
      });
      tbody.appendChild(tr);
    });
  }

  document.getElementById('refreshManageExamsBtn').addEventListener('click', loadExams);

  async function openExam(examId, returnTab = 'exams') {
    runnerReturnTab = returnTab;
    const data = await api(`take_exam?examId=${encodeURIComponent(examId)}&lang=${encodeURIComponent(currentLang)}`);
    state.currentExam = data.exam;
    state.currentAttempt = data.my_attempt || null;

    const totalScore = state.currentExam.total_score || 100;
    const perQ = state.currentExam.question_count ? (totalScore / state.currentExam.question_count).toFixed(2) : totalScore;
    document.getElementById('runnerTitle').textContent = state.currentExam.title;
    document.getElementById('runnerCodeVersion').textContent = t('runner.meta', {
      code: state.currentExam.exam_code,
      version: String(state.currentExam.exam_version || '').replace(/^v/i, ''),
      total: totalScore,
      perQ
    });

    renderRunner(state.currentExam, state.currentAttempt);
    switchTab('runner');
  }

  function renderRunner(exam, attempt) {
    const form = document.getElementById('examForm');
    form.innerHTML = '';
    const locked = !!attempt && !exam.retake_allowed;
    const refBox = document.getElementById('runnerRefDocs');
    const banner = document.getElementById('runnerResultBanner');
    const pdfBtn = document.getElementById('downloadAttemptPdfBtn');
    const submitBtn = document.getElementById('submitExamBtn');

    if (refBox) {
      if (Array.isArray(exam.reference_documents) && exam.reference_documents.length > 0) {
        const links = exam.reference_documents.map(d =>
          `<a class="ref-doc-link" href="${buildDocumentViewUrl(d.id)}" target="_blank" rel="noopener">📄 ${escapeHtml(d.title || d.id)}</a>`
        ).join('');
        refBox.innerHTML = `<span style="font-weight:600;">${escapeHtml(t('runner.ref_docs_label'))}</span>${links}`;
        refBox.classList.remove('hidden');
      } else {
        refBox.innerHTML = '';
        refBox.classList.add('hidden');
      }
    }

    if (attempt) {
      banner.textContent = t('runner.result_banner', { score: attempt.score, maxScore: attempt.max_score });
      banner.classList.remove('hidden');
      pdfBtn.href = `${ACTION_BASE}/export_attempt_pdf?examId=${encodeURIComponent(exam.id)}&lang=${encodeURIComponent(currentLang)}`;
      pdfBtn.classList.remove('hidden');
    } else {
      banner.classList.add('hidden');
      pdfBtn.classList.add('hidden');
    }

    submitBtn.classList.toggle('hidden', locked);

    const prevAnswers = attempt ? (attempt.answers || {}) : {};
    const prevResults = attempt ? (attempt.results || {}) : {};

    (exam.questions || []).forEach((q, idx) => {
      const card = document.createElement('div');
      card.className = 'question-card';
      const res = prevResults[q.id];
      const badgeHtml = res
        ? `<span class="badge ${res.correct ? 'success' : 'danger'}">${escapeHtml(res.correct ? t('runner.correct') : t('runner.incorrect'))}</span>`
        : '';

      const titleDiv = document.createElement('div');
      titleDiv.className = 'question-title';
      titleDiv.innerHTML = `${idx + 1}. ${escapeHtml(q.prompt)} ${badgeHtml}`;
      card.appendChild(titleDiv);

      if (q.type === 'TRUE_FALSE') {
        ['true', 'false'].forEach(val => {
          const label = document.createElement('label');
          label.className = 'choice-item';
          const checked = String(prevAnswers[q.id] || '').toLowerCase() === val ? 'checked' : '';
          label.innerHTML = `<input type="radio" name="${q.id}" value="${val}" ${checked} ${locked ? 'disabled' : ''}> <span>${escapeHtml(val === 'true' ? t('runner.true_label') : t('runner.false_label'))}</span>`;
          card.appendChild(label);
        });
      } else if (q.type === 'SINGLE_CHOICE') {
        (q.choices || []).forEach(c => {
          const label = document.createElement('label');
          label.className = 'choice-item';
          const checked = prevAnswers[q.id] === c.id ? 'checked' : '';
          label.innerHTML = `<input type="radio" name="${q.id}" value="${c.id}" ${checked} ${locked ? 'disabled' : ''}> <span>${escapeHtml(c.text)}</span>`;
          card.appendChild(label);
        });
      } else {
        const selectedArr = Array.isArray(prevAnswers[q.id]) ? prevAnswers[q.id] : [];
        (q.choices || []).forEach(c => {
          const label = document.createElement('label');
          label.className = 'choice-item';
          const checked = selectedArr.includes(c.id) ? 'checked' : '';
          label.innerHTML = `<input type="checkbox" name="${q.id}" value="${c.id}" ${checked} ${locked ? 'disabled' : ''}> <span>${escapeHtml(c.text)}</span>`;
          card.appendChild(label);
        });
      }
      form.appendChild(card);
    });
  }

  document.getElementById('submitExamBtn').addEventListener('click', async () => {
    if (!state.currentExam) return;
    const answers = {};
    const unanswered = [];
    const cards = document.querySelectorAll('#examForm .question-card');
    (state.currentExam.questions || []).forEach((q, idx) => {
      let answered = false;
      if (q.type === 'MULTIPLE_CHOICE') {
        const vals = Array.from(document.querySelectorAll(`input[name="${q.id}"]:checked`)).map(el => el.value);
        answers[q.id] = vals;
        answered = vals.length > 0;
      } else {
        const checked = document.querySelector(`input[name="${q.id}"]:checked`);
        if (checked) {
          answers[q.id] = checked.value;
          answered = true;
        }
      }
      if (cards[idx]) {
        cards[idx].classList.toggle('unanswered', !answered);
      }
      if (!answered) {
        unanswered.push(idx + 1);
      }
    });

    if (unanswered.length > 0) {
      showAlert(t('runner.unanswered_warning', { questions: unanswered.join(', ') }), 'error');
      const firstUnanswered = document.querySelector('#examForm .question-card.unanswered');
      if (firstUnanswered) {
        firstUnanswered.scrollIntoView({ behavior: 'smooth', block: 'center' });
      }
      return;
    }

    try {
      const res = await api('submit_exam', {
        method: 'POST',
        body: JSON.stringify({ exam_id: state.currentExam.id, answers })
      });
      state.currentAttempt = res.attempt;
      renderRunner(state.currentExam, state.currentAttempt);
      showAlert(t('runner.submitted_success'), 'success');
    } catch (e) {
      showAlert(e.message, 'error');
    }
  });

  function isOwnAttempt(att) {
    if (!state.user || !att) return false;
    if (state.user.user_id && att.user_id === state.user.user_id) return true;
    if (state.user.username && att.username && att.username.toLowerCase() === state.user.username.toLowerCase()) return true;
    return false;
  }

  function isFullScore(score, maxScore) {
    const s = Number(score);
    const m = Number(maxScore);
    return Number.isFinite(s) && Number.isFinite(m) && m > 0 && s >= m - 1e-6;
  }

  function formatScoreNumber(val) {
    const num = Number(val);
    if (!Number.isFinite(num)) return '-';
    return Math.abs(num - Math.round(num)) < 1e-9 ? String(Math.round(num)) : num.toFixed(2).replace(/0+$/, '').replace(/\.$/, '');
  }

  function syncScoresFilterControlStates() {
    const isNotTakenOnly = scoresState.completion === 'not_taken';
    ['scoresPresetFilter', 'summaryFromDate', 'summaryToDate'].forEach(id => {
      const el = document.getElementById(id);
      if (el) el.disabled = isNotTakenOnly;
    });
    const exportBtn = document.getElementById('exportSummaryPdfBtn');
    if (exportBtn) {
      exportBtn.disabled = isNotTakenOnly;
      exportBtn.title = isNotTakenOnly ? t('scores.export_pdf_completed_only') : '';
    }
  }

  function validateScoresFilters() {
    const fromStr = document.getElementById('summaryFromDate') ? document.getElementById('summaryFromDate').value : '';
    const toStr = document.getElementById('summaryToDate') ? document.getElementById('summaryToDate').value : '';

    if (scoresState.completion !== 'not_taken') {
      if (fromStr && toStr && fromStr > toStr) {
        return t('scores.invalid_date_range');
      }
    }
    return '';
  }

  function renderScoresKpiBar(completedRows, untakenCount) {
    const bar = document.getElementById('scoresKpiBar');
    if (!bar) return;
    const completedCount = completedRows.length;
    const totalCount = completedCount + untakenCount;
    let avgStr = '-';
    let fullCount = 0;
    if (completedCount > 0) {
      let sum = 0;
      completedRows.forEach(row => {
        const s = Number(row.score) || 0;
        sum += s;
        if (isFullScore(row.score, row.max_score)) fullCount++;
      });
      avgStr = formatScoreNumber(sum / completedCount);
    }

    const pills = [
      `<span class="kpi-pill kpi-accent"><span>${escapeHtml(t('scores.kpi_total'))}</span><strong>${totalCount}</strong></span>`
    ];
    if (scoresState.completion === 'all') {
      pills.push(`<span class="kpi-pill"><span>${escapeHtml(t('scores.kpi_completed'))}</span><strong>${completedCount}</strong></span>`);
      pills.push(`<span class="kpi-pill kpi-warning"><span>${escapeHtml(t('scores.kpi_not_taken'))}</span><strong>${untakenCount}</strong></span>`);
    } else if (scoresState.completion === 'not_taken') {
      pills.push(`<span class="kpi-pill kpi-warning"><span>${escapeHtml(t('scores.kpi_not_taken'))}</span><strong>${untakenCount}</strong></span>`);
    }
    if (scoresState.completion !== 'not_taken') {
      pills.push(`<span class="kpi-pill"><span>${escapeHtml(t('scores.kpi_avg'))}</span><strong>${escapeHtml(avgStr)}</strong></span>`);
      pills.push(`<span class="kpi-pill kpi-success"><span>${escapeHtml(t('scores.kpi_full'))}</span><strong>${fullCount}</strong></span>`);
    }
    bar.innerHTML = pills.join('');
  }

  async function loadScores() {
    try {
      const [examsData, attemptsData] = await Promise.all([
        api(`exams?lang=${encodeURIComponent(currentLang)}`),
        api(`attempts?lang=${encodeURIComponent(currentLang)}`)
      ]);
      state.exams = examsData.exams || [];
      state.attempts = attemptsData.attempts || [];
      renderMyExams();
      renderScoresOwnerFilter();
      renderSummaryExamFilter();
      renderScores();
    } catch (e) {
      showAlert(e.message, 'error');
    }
  }

  function renderScores() {
    const tbody = document.getElementById('scoresTableBody');
    if (!tbody) return;
    syncScoresFilterControlStates();
    updateTableSortIndicators('scores', scoresState);
    tbody.innerHTML = '';

    const errBox = document.getElementById('scoresFilterError');
    const validationErr = validateScoresFilters();
    if (errBox) {
      if (validationErr) {
        errBox.textContent = validationErr;
        errBox.classList.remove('hidden');
      } else {
        errBox.textContent = '';
        errBox.classList.add('hidden');
      }
    }
    if (validationErr) {
      renderScoresKpiBar([], 0);
      updateListPagination('scores', scoresState, 0);
      tbody.innerHTML = `<tr><td colspan="7" class="subtitle">${escapeHtml(validationErr)}</td></tr>`;
      return;
    }

    const examFilter = document.getElementById('summaryExamId') ? document.getElementById('summaryExamId').value : '';
    const fromStr = document.getElementById('summaryFromDate') ? document.getElementById('summaryFromDate').value : '';
    const toStr = document.getElementById('summaryToDate') ? document.getElementById('summaryToDate').value : '';
    const fromMs = fromStr ? new Date(`${fromStr}T00:00:00`).getTime() : null;
    const toMs = toStr ? new Date(`${toStr}T23:59:59.999`).getTime() : null;
    const q = scoresState.q.trim().toLowerCase();
    const hasScoreFilter = Boolean(scoresState.preset && scoresState.preset !== 'all');
    const hasDateFilter = Boolean(fromStr || toStr);

    const examById = new Map(state.exams.map(e => [e.id, e]));
    const ownAttemptExamIds = new Set();
    state.exams.forEach(e => {
      if (e.my_attempt) ownAttemptExamIds.add(e.id);
    });
    state.attempts.forEach(att => {
      if (isOwnAttempt(att)) ownAttemptExamIds.add(att.exam_id);
    });

    const completedRows = [];
    if (scoresState.completion === 'completed' || scoresState.completion === 'all') {
      state.attempts.forEach(att => {
        const linkedExam = examById.get(att.exam_id) || null;
        const examStatus = linkedExam ? getExamStatus(linkedExam) : (att.exam_status || 'deleted');
        const ownerLabel = resolveOwnerLabel(att, linkedExam);

        if (examFilter && att.exam_id !== examFilter) return;
        if (scoresState.examStatus !== 'all' && examStatus !== scoresState.examStatus) return;
        if (scoresState.owner && ownerLabel !== scoresState.owner) return;
        if (fromMs && !Number.isNaN(fromMs) && (att.submitted_at || 0) < fromMs) return;
        if (toMs && !Number.isNaN(toMs) && (att.submitted_at || 0) > toMs) return;

        const scoreNum = Number(att.score) || 0;
        const maxScoreNum = Number(att.max_score) || 0;
        if (scoresState.preset === 'full' && !isFullScore(scoreNum, maxScoreNum)) return;
        if (scoresState.preset === 'lt_60' && !(scoreNum < 60 - 1e-9)) return;
        if (scoresState.preset === 'gte_60' && scoreNum < 60 - 1e-6) return;
        if (scoresState.preset === 'gte_80' && scoreNum < 80 - 1e-6) return;

        if (q) {
          const hay = `${att.exam_code || ''} ${att.exam_version || ''} ${att.exam_title || ''} ${ownerLabel} ${att.display_name || ''} ${att.username || ''} ${att.email || ''}`.toLowerCase();
          if (!hay.includes(q)) return;
        }

        completedRows.push({
          kind: 'attempt',
          exam_id: att.exam_id,
          exam_code: att.exam_code || '',
          exam_version: att.exam_version || '',
          exam_title: att.exam_title || '',
          exam_status: examStatus,
          owner_label: ownerLabel,
          user_id: att.user_id,
          username: att.username || '',
          display_name: att.display_name || att.username || '',
          score: scoreNum,
          max_score: maxScoreNum,
          submitted_at: att.submitted_at || 0,
          linkedExam,
          attempt: att
        });
      });
    }

    const untakenRows = [];
    const includeUntaken = scoresState.completion === 'not_taken'
      || (scoresState.completion === 'all' && !hasScoreFilter && !hasDateFilter);
    if (includeUntaken) {
      const meName = state.user ? (state.user.display_name || state.user.username || '') : '';
      const meUsername = state.user ? (state.user.username || '') : '';
      state.exams.forEach(exam => {
        if (!(exam.has_take_access || exam.can_take)) return;
        if (ownAttemptExamIds.has(exam.id)) return;
        const examStatus = getExamStatus(exam);
        const ownerLabel = resolveOwnerLabel(exam, null);

        if (examFilter && exam.id !== examFilter) return;
        if (scoresState.examStatus !== 'all' && examStatus !== scoresState.examStatus) return;
        if (scoresState.owner && ownerLabel !== scoresState.owner) return;

        if (q) {
          const hay = `${exam.exam_code || ''} ${exam.exam_version || ''} ${exam.title || ''} ${ownerLabel} ${meName} ${meUsername}`.toLowerCase();
          if (!hay.includes(q)) return;
        }

        untakenRows.push({
          kind: 'not_taken',
          exam_id: exam.id,
          exam_code: exam.exam_code || '',
          exam_version: exam.exam_version || '',
          exam_title: exam.title || '',
          exam_status: examStatus,
          owner_label: ownerLabel,
          user_id: state.user ? state.user.user_id : '',
          username: meUsername,
          display_name: meName,
          score: -1,
          max_score: Number(exam.total_score) || 100,
          submitted_at: 0,
          linkedExam: exam,
          attempt: null
        });
      });
    }

    renderScoresKpiBar(completedRows, untakenRows.length);

    const list = completedRows.concat(untakenRows);
    const dir = scoresState.asc ? 1 : -1;
    list.sort((a, b) => {
      switch (scoresState.sort) {
        case 'exam_code':
          return dir * compareStr(`${a.exam_code} ${a.exam_version}`, `${b.exam_code} ${b.exam_version}`);
        case 'exam_title':
          return dir * compareStr(a.exam_title, b.exam_title);
        case 'owner_label':
          return dir * compareStr(a.owner_label, b.owner_label);
        case 'examinee':
          return dir * compareStr(a.display_name || a.username, b.display_name || b.username);
        case 'score':
          return dir * ((Number(a.score) || 0) - (Number(b.score) || 0));
        case 'submitted_at':
        default:
          if (a.kind !== b.kind) {
            return a.kind === 'attempt' ? -1 : 1;
          }
          if (a.kind === 'not_taken') {
            return compareStr(`${a.exam_code} ${a.exam_version}`, `${b.exam_code} ${b.exam_version}`);
          }
          return dir * ((a.submitted_at || 0) - (b.submitted_at || 0));
      }
    });

    const total = list.length;
    updateListPagination('scores', scoresState, total);
    if (!total) {
      tbody.innerHTML = `<tr><td colspan="7" class="subtitle">${escapeHtml(t('scores.empty'))}</td></tr>`;
      return;
    }

    const start = (scoresState.page - 1) * scoresState.limit;
    const pageItems = list.slice(start, start + scoresState.limit);
    pageItems.forEach(row => {
      const tr = document.createElement('tr');
      const hasValidStatus = row.exam_status === 'enabled' || row.exam_status === 'disabled' || row.exam_status === 'voided';
      const badgeCls = hasValidStatus ? getExamStatusBadgeClass(row.exam_status) : '';
      const badgeTitle = hasValidStatus ? getExamStatusLabel(row.exam_status) : '';
      const examineeText = row.username ? `${row.display_name || row.username} (${row.username})` : (row.display_name || '-');

      if (row.kind === 'attempt') {
        const att = row.attempt;
        const linkedExam = row.linkedExam;
        const own = isOwnAttempt(att);
        const canOpenResult = own && Boolean(linkedExam);
        const canRetake = canOpenResult && row.exam_status === 'enabled' && linkedExam.can_take && linkedExam.retake_allowed;
        const full = isFullScore(row.score, row.max_score);
        const dateStr = row.submitted_at ? formatDocDate(row.submitted_at) : '-';
        const titleHtml = canOpenResult
          ? `<button type="button" class="exam-title-link btn-score-open">${escapeHtml(row.exam_title)}</button>`
          : escapeHtml(row.exam_title);
        const scoreHtml = `<span class="score-cell-wrap"><strong>${escapeHtml(formatScoreNumber(row.score))} / ${escapeHtml(formatScoreNumber(row.max_score))}</strong>${full ? `<span class="badge success">${escapeHtml(t('scores.full_score_badge'))}</span>` : ''}</span>`;
        const openBtnLabel = canRetake ? t('exams.retake_exam') : t('exams.view_result');
        const openBtnHtml = canOpenResult
          ? `<button type="button" class="btn ${canRetake ? 'btn-primary' : 'btn-secondary'} btn-sm btn-score-open">${escapeHtml(openBtnLabel)}</button>`
          : '';
        const pdfUrl = `${ACTION_BASE}/export_attempt_pdf?examId=${encodeURIComponent(att.exam_id)}&userId=${encodeURIComponent(att.user_id)}&lang=${encodeURIComponent(currentLang)}`;

        tr.innerHTML = `
          <td class="col-code"><span class="badge ${badgeCls}"${badgeTitle ? ` title="${escapeHtml(badgeTitle)}"` : ''}>${escapeHtml(formatCodeVersion(row.exam_code, row.exam_version))}</span></td>
          <td class="col-title col-title-compact">${titleHtml}</td>
          <td class="col-compact">${scoreHtml}</td>
          <td class="col-compact"><div class="row-actions">${openBtnHtml}<a class="btn btn-secondary btn-sm" href="${pdfUrl}" target="_blank">${escapeHtml(t('scores.download_pdf'))}</a></div></td>
          <td class="col-compact">${escapeHtml(examineeText)}</td>
          <td class="col-compact">${escapeHtml(row.owner_label || '')}</td>
          <td class="col-trailing">${escapeHtml(dateStr)}</td>
        `;
        tr.querySelectorAll('.btn-score-open').forEach(btn => {
          btn.addEventListener('click', () => openExam(row.exam_id, 'scores'));
        });
      } else {
        const exam = row.linkedExam;
        const canStart = row.exam_status === 'enabled' && exam && exam.can_take;
        const titleHtml = canStart
          ? `<button type="button" class="exam-title-link btn-score-start">${escapeHtml(row.exam_title)}</button>`
          : escapeHtml(row.exam_title);
        const actionHtml = canStart
          ? `<button type="button" class="btn btn-primary btn-sm btn-score-start">${escapeHtml(t('exams.start_exam'))}</button>`
          : `<span class="badge ${badgeCls}">${escapeHtml(badgeTitle || '-')}</span>`;

        tr.innerHTML = `
          <td class="col-code"><span class="badge ${badgeCls}"${badgeTitle ? ` title="${escapeHtml(badgeTitle)}"` : ''}>${escapeHtml(formatCodeVersion(row.exam_code, row.exam_version))}</span></td>
          <td class="col-title col-title-compact">${titleHtml}</td>
          <td class="col-compact"><span class="badge warning">${escapeHtml(t('scores.status_not_taken'))}</span></td>
          <td class="col-compact"><div class="row-actions">${actionHtml}</div></td>
          <td class="col-compact">${escapeHtml(examineeText)}</td>
          <td class="col-compact">${escapeHtml(row.owner_label || '')}</td>
          <td class="col-trailing">-</td>
        `;
        tr.querySelectorAll('.btn-score-start').forEach(btn => {
          btn.addEventListener('click', () => openExam(row.exam_id, 'scores'));
        });
      }
      tbody.appendChild(tr);
    });
  }

  document.getElementById('refreshScoresBtn').addEventListener('click', loadScores);

  document.getElementById('resetScoresFiltersBtn').addEventListener('click', () => {
    scoresState.completion = 'completed';
    scoresState.examStatus = 'all';
    scoresState.owner = '';
    scoresState.preset = 'all';
    scoresState.q = '';
    scoresState.sort = 'submitted_at';
    scoresState.asc = false;
    scoresState.page = 1;

    const setVal = (id, val) => {
      const el = document.getElementById(id);
      if (el) el.value = val;
    };
    setVal('scoresCompletionFilter', 'completed');
    setVal('scoresExamStatusFilter', 'all');
    setVal('scoresOwnerFilter', '');
    setVal('summaryExamId', '');
    setVal('scoresPresetFilter', 'all');
    setVal('summaryFromDate', '');
    setVal('summaryToDate', '');
    setVal('scoresSearch', '');

    renderScoresOwnerFilter();
    renderSummaryExamFilter();
    renderScores();
  });

  document.getElementById('exportSummaryPdfBtn').addEventListener('click', () => {
    if (scoresState.completion === 'not_taken') {
      showAlert(t('scores.export_pdf_completed_only'), 'info');
      return;
    }
    const validationErr = validateScoresFilters();
    if (validationErr) {
      showAlert(validationErr, 'error');
      return;
    }
    const params = new URLSearchParams();
    const fromDate = document.getElementById('summaryFromDate') ? document.getElementById('summaryFromDate').value : '';
    const toDate = document.getElementById('summaryToDate') ? document.getElementById('summaryToDate').value : '';
    const examId = document.getElementById('summaryExamId') ? document.getElementById('summaryExamId').value : '';
    if (fromDate) params.set('from', fromDate);
    if (toDate) params.set('to', toDate);
    if (examId) params.set('examId', examId);
    if (scoresState.examStatus && scoresState.examStatus !== 'all') params.set('examStatus', scoresState.examStatus);
    if (scoresState.owner) params.set('owner', scoresState.owner);
    if (scoresState.preset && scoresState.preset !== 'all') params.set('scorePreset', scoresState.preset);
    if (scoresState.q.trim()) params.set('q', scoresState.q.trim());
    params.set('lang', currentLang);
    window.open(`${ACTION_BASE}/export_summary_pdf?${params.toString()}`, '_blank');
  });

  document.getElementById('giftFileInput').addEventListener('change', (e) => {
    const file = e.target.files[0];
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => {
      document.getElementById('giftTextarea').value = reader.result;
    };
    reader.readAsText(file, 'UTF-8');
  });

  document.getElementById('previewGiftBtn').addEventListener('click', async () => {
    try {
      const gift = document.getElementById('giftTextarea').value;
      const data = await api('parse_gift', { method: 'POST', body: JSON.stringify({ gift }) });
      const box = document.getElementById('giftPreviewBox');
      box.innerHTML = `<strong>${escapeHtml(t('manage.preview_header', { count: data.count }))}</strong><br>` +
        data.questions.map((q, i) => `${i + 1}. [${q.type}] ${escapeHtml(q.prompt)}`).join('<br>');
      box.classList.remove('hidden');
    } catch (e) {
      showAlert(e.message, 'error');
    }
  });

  document.getElementById('saveExamBtn').addEventListener('click', async () => {
    try {
      const ownerGroupId = state.teacherGroups.length === 1
        ? state.teacherGroups[0].id
        : (document.getElementById('examOwnerGroupId') ? document.getElementById('examOwnerGroupId').value : '');
      const payload = {
        title: document.getElementById('examTitle').value.trim(),
        exam_code: document.getElementById('examCode').value.trim(),
        exam_version: document.getElementById('examVersion').value.trim(),
        total_score: Number(document.getElementById('examTotalScore').value) || 100,
        owner_group_id: ownerGroupId,
        retake_allowed: document.getElementById('examRetakeAllowed').checked,
        enabled: document.getElementById('examEnabled').checked,
        reference_document_ids: Array.from(state.selectedCreateRefDocIds),
        gift: document.getElementById('giftTextarea').value
      };
      if (!payload.title || !payload.exam_code || !payload.exam_version || !payload.gift.trim()) {
        showAlert(t('error.ValidationError'), 'error');
        return;
      }
      await api('save_exam', { method: 'POST', body: JSON.stringify(payload) });
      showAlert(t('manage.saved_success'), 'success');
      document.getElementById('examTitle').value = '';
      document.getElementById('examCode').value = '';
      document.getElementById('examVersion').value = '';
      document.getElementById('examTotalScore').value = '100';
      document.getElementById('examEnabled').checked = true;
      document.getElementById('giftTextarea').value = '';
      document.getElementById('giftPreviewBox').classList.add('hidden');
      state.selectedCreateRefDocIds.clear();
      renderCreateRefDocsChecklist();
      setCreateExamPanelExpanded(false);
      await loadExams();
    } catch (e) {
      showAlert(e.message, 'error');
    }
  });

  function renderChecklistModal(title, data, onToggle) {
    document.getElementById('aclModalTitle').textContent = title;
    const usersBox = document.getElementById('aclUsersList');
    usersBox.innerHTML = '';
    (data.users || []).forEach(u => {
      const label = document.createElement('label');
      label.className = 'acl-item';
      label.innerHTML = `<input type="checkbox" ${u.allowed ? 'checked' : ''}> <span>${escapeHtml(u.name || u.username)} (${escapeHtml(u.username)})</span>`;
      label.querySelector('input').addEventListener('change', e => onToggle('USER', u.id, e));
      usersBox.appendChild(label);
    });

    const groupsBox = document.getElementById('aclGroupsList');
    groupsBox.innerHTML = '';
    (data.groups || []).forEach(g => {
      const label = document.createElement('label');
      label.className = 'acl-item';
      const groupTitle = g.description
        ? `${escapeHtml(g.name)} <span class="subtitle">(${escapeHtml(g.description)})</span>`
        : escapeHtml(g.name);
      label.innerHTML = `<input type="checkbox" ${g.allowed ? 'checked' : ''}> <span>${groupTitle}</span>`;
      label.querySelector('input').addEventListener('change', e => onToggle('GROUP', g.id, e));
      groupsBox.appendChild(label);
    });
    document.getElementById('aclModal').classList.remove('hidden');
  }

  async function openAclModal(exam) {
    try {
      const data = await api(`list_acl_targets?examId=${encodeURIComponent(exam.id)}`);
      renderChecklistModal(t('acl.modal_title', { title: exam.title }), data, async (targetType, targetId, e) => {
        try {
          await api('set_exam_acl', {
            method: 'POST',
            body: JSON.stringify({ exam_id: exam.id, target_type: targetType, target_id: targetId, allow: e.target.checked })
          });
        } catch (err) {
          e.target.checked = !e.target.checked;
          showAlert(err.message, 'error');
        }
      });
    } catch (e) {
      showAlert(e.message, 'error');
    }
  }

  document.getElementById('openTeachersModalBtn').addEventListener('click', async () => {
    try {
      const data = await api('list_teachers');
      renderChecklistModal(t('acl.teachers_modal_title'), data, async (targetType, targetId, e) => {
        try {
          await api('set_teacher', {
            method: 'POST',
            body: JSON.stringify({ target_type: targetType, target_id: targetId, allow: e.target.checked })
          });
        } catch (err) {
          e.target.checked = !e.target.checked;
          showAlert(err.message, 'error');
        }
      });
    } catch (e) {
      showAlert(e.message, 'error');
    }
  });

  document.getElementById('closeAclModalBtn').addEventListener('click', () => {
    document.getElementById('aclModal').classList.add('hidden');
  });

  function formatDocDate(ts) {
    if (!ts) return '-';
    const d = new Date(ts);
    const pad = n => String(n).padStart(2, '0');
    return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
  }

  const createRefState = { offset: 0, limit: 10, total: 0, sort: 'create_date', asc: false, q: '' };
  const modalRefState = { offset: 0, limit: 10, total: 0, sort: 'create_date', asc: false, q: '' };
  let createRefSearchTimer = null;
  let modalRefSearchTimer = null;
  let modalRefDocsItems = [];
  let modalRefDocsExam = null;

  function updateSortIndicators(prefix, st) {
    const titleInd = document.getElementById(`${prefix}SortTitle`);
    const dateInd = document.getElementById(`${prefix}SortDate`);
    if (titleInd) titleInd.textContent = st.sort === 'title' ? (st.asc ? '▲' : '▼') : '';
    if (dateInd) dateInd.textContent = st.sort === 'create_date' ? (st.asc ? '▲' : '▼') : '';
  }

  function updateCreateRefSelectedBadge() {
    const badge = document.getElementById('createRefDocsSelectedBadge');
    if (!badge) return;
    const count = state.selectedCreateRefDocIds.size;
    if (count > 0) {
      badge.textContent = t('manage.ref_docs_selected_count', { count });
      badge.classList.remove('hidden');
    } else {
      badge.textContent = '';
      badge.classList.add('hidden');
    }
  }

  function updatePaginationBar(prefix, st) {
    const totalPages = Math.max(1, Math.ceil(st.total / st.limit));
    const currentPage = Math.floor(st.offset / st.limit) + 1;
    const infoEl = document.getElementById(`${prefix}RefDocsPageInfo`);
    const prevBtn = document.getElementById(`${prefix}RefDocsPrev`);
    const nextBtn = document.getElementById(`${prefix}RefDocsNext`);
    if (infoEl) {
      infoEl.textContent = t('manage.page_info', { page: currentPage, pages: totalPages, total: st.total });
    }
    if (prevBtn) prevBtn.disabled = st.offset <= 0;
    if (nextBtn) nextBtn.disabled = st.offset + st.limit >= st.total;
  }

  async function loadCreateRefDocs() {
    try {
      const params = new URLSearchParams({
        q: createRefState.q,
        sort: createRefState.sort,
        asc: String(createRefState.asc),
        offset: String(createRefState.offset),
        limit: String(createRefState.limit)
      });
      const data = await api(`list_reference_documents?${params.toString()}`);
      state.availableRefDocs = data.documents || [];
      createRefState.total = data.total || 0;
      renderCreateRefDocsChecklist();
    } catch (e) {
      // Ignore quietly if not teacher
    }
  }

  function renderCreateRefDocsChecklist() {
    const tbody = document.getElementById('createRefDocsList');
    if (!tbody) return;
    updateSortIndicators('create', createRefState);
    updateCreateRefSelectedBadge();
    updatePaginationBar('create', createRefState);
    tbody.innerHTML = '';
    if (!state.availableRefDocs.length) {
      tbody.innerHTML = `<tr><td colspan="3" class="subtitle">${escapeHtml(t('manage.ref_docs_empty'))}</td></tr>`;
      return;
    }
    state.availableRefDocs.forEach(d => {
      const tr = document.createElement('tr');
      const checked = state.selectedCreateRefDocIds.has(d.id) ? 'checked' : '';
      tr.innerHTML = `
        <td><input type="checkbox" ${checked}></td>
        <td style="text-align:left;"><span class="ref-doc-row-label">📄 ${escapeHtml(d.title)}</span></td>
        <td>${escapeHtml(formatDocDate(d.create_date))}</td>
      `;
      const cb = tr.querySelector('input[type="checkbox"]');
      const label = tr.querySelector('.ref-doc-row-label');
      label.addEventListener('click', () => {
        cb.checked = !cb.checked;
        cb.dispatchEvent(new Event('change'));
      });
      cb.addEventListener('change', e => {
        if (e.target.checked) {
          state.selectedCreateRefDocIds.add(d.id);
        } else {
          state.selectedCreateRefDocIds.delete(d.id);
        }
        updateCreateRefSelectedBadge();
      });
      tbody.appendChild(tr);
    });
  }

  const createRefSearchEl = document.getElementById('createRefDocsSearch');
  if (createRefSearchEl) {
    createRefSearchEl.addEventListener('input', () => {
      clearTimeout(createRefSearchTimer);
      createRefSearchTimer = setTimeout(() => {
        createRefState.q = createRefSearchEl.value.trim();
        createRefState.offset = 0;
        loadCreateRefDocs();
      }, 250);
    });
  }

  const createPrevBtn = document.getElementById('createRefDocsPrev');
  if (createPrevBtn) {
    createPrevBtn.addEventListener('click', () => {
      if (createRefState.offset > 0) {
        createRefState.offset = Math.max(0, createRefState.offset - createRefState.limit);
        loadCreateRefDocs();
      }
    });
  }
  const createNextBtn = document.getElementById('createRefDocsNext');
  if (createNextBtn) {
    createNextBtn.addEventListener('click', () => {
      if (createRefState.offset + createRefState.limit < createRefState.total) {
        createRefState.offset += createRefState.limit;
        loadCreateRefDocs();
      }
    });
  }

  async function loadModalRefDocs() {
    if (!modalRefDocsExam) return;
    const params = new URLSearchParams({
      examId: modalRefDocsExam.id,
      q: modalRefState.q,
      sort: modalRefState.sort,
      asc: String(modalRefState.asc),
      offset: String(modalRefState.offset),
      limit: String(modalRefState.limit)
    });
    const data = await api(`list_reference_documents?${params.toString()}`);
    modalRefDocsItems = data.documents || [];
    modalRefState.total = data.total || 0;
    renderModalRefDocsChecklist();
  }

  function renderModalRefDocsChecklist() {
    const tbody = document.getElementById('modalRefDocsList');
    if (!tbody || !modalRefDocsExam) return;
    updateSortIndicators('modal', modalRefState);
    updatePaginationBar('modal', modalRefState);
    tbody.innerHTML = '';
    if (!modalRefDocsItems.length) {
      tbody.innerHTML = `<tr><td colspan="3" class="subtitle">${escapeHtml(t('manage.ref_docs_empty'))}</td></tr>`;
      return;
    }
    modalRefDocsItems.forEach(d => {
      const tr = document.createElement('tr');
      tr.innerHTML = `
        <td><input type="checkbox" ${d.allowed ? 'checked' : ''}></td>
        <td style="text-align:left;"><span class="ref-doc-row-label">📄 ${escapeHtml(d.title)}</span></td>
        <td>${escapeHtml(formatDocDate(d.create_date))}</td>
      `;
      const cb = tr.querySelector('input[type="checkbox"]');
      const label = tr.querySelector('.ref-doc-row-label');
      label.addEventListener('click', () => {
        cb.checked = !cb.checked;
        cb.dispatchEvent(new Event('change'));
      });
      cb.addEventListener('change', async e => {
        try {
          await api('set_exam_reference_documents', {
            method: 'POST',
            body: JSON.stringify({ exam_id: modalRefDocsExam.id, document_id: d.id, allow: e.target.checked })
          });
          d.allowed = e.target.checked;
          await loadExams();
        } catch (err) {
          e.target.checked = !e.target.checked;
          showAlert(err.message, 'error');
        }
      });
      tbody.appendChild(tr);
    });
  }

  async function openRefDocsModal(exam) {
    try {
      modalRefDocsExam = exam;
      modalRefState.offset = 0;
      modalRefState.q = '';
      modalRefState.sort = 'create_date';
      modalRefState.asc = false;
      const searchEl = document.getElementById('modalRefDocsSearch');
      if (searchEl) searchEl.value = '';
      document.getElementById('refDocsModalTitle').textContent = t('manage.ref_docs_modal_title', { title: exam.title });
      await loadModalRefDocs();
      document.getElementById('refDocsModal').classList.remove('hidden');
    } catch (e) {
      showAlert(e.message, 'error');
    }
  }

  const modalRefSearchEl = document.getElementById('modalRefDocsSearch');
  if (modalRefSearchEl) {
    modalRefSearchEl.addEventListener('input', () => {
      clearTimeout(modalRefSearchTimer);
      modalRefSearchTimer = setTimeout(() => {
        modalRefState.q = modalRefSearchEl.value.trim();
        modalRefState.offset = 0;
        loadModalRefDocs();
      }, 250);
    });
  }

  const modalPrevBtn = document.getElementById('modalRefDocsPrev');
  if (modalPrevBtn) {
    modalPrevBtn.addEventListener('click', () => {
      if (modalRefState.offset > 0) {
        modalRefState.offset = Math.max(0, modalRefState.offset - modalRefState.limit);
        loadModalRefDocs();
      }
    });
  }
  const modalNextBtn = document.getElementById('modalRefDocsNext');
  if (modalNextBtn) {
    modalNextBtn.addEventListener('click', () => {
      if (modalRefState.offset + modalRefState.limit < modalRefState.total) {
        modalRefState.offset += modalRefState.limit;
        loadModalRefDocs();
      }
    });
  }

  document.querySelectorAll('.sortable-th').forEach(th => {
    th.addEventListener('click', () => {
      const picker = th.dataset.picker;
      const table = th.dataset.table;
      const sortField = th.dataset.sort;
      if (picker) {
        const st = picker === 'modal' ? modalRefState : createRefState;
        if (st.sort === sortField) {
          st.asc = !st.asc;
        } else {
          st.sort = sortField;
          st.asc = sortField === 'title';
        }
        st.offset = 0;
        if (picker === 'modal') {
          loadModalRefDocs();
        } else {
          loadCreateRefDocs();
        }
      } else if (table === 'scores') {
        if (scoresState.sort === sortField) {
          scoresState.asc = !scoresState.asc;
        } else {
          scoresState.sort = sortField;
          scoresState.asc = sortField !== 'submitted_at' && sortField !== 'score';
        }
        scoresState.page = 1;
        renderScores();
      } else if (table === 'myexams') {
        if (myExamsState.colSort === sortField) {
          myExamsState.colAsc = !myExamsState.colAsc;
        } else {
          myExamsState.colSort = sortField;
          myExamsState.colAsc = sortField !== 'score' && sortField !== 'question_count';
        }
        myExamsState.page = 1;
        renderMyExams();
      } else if (table === 'manage') {
        if (manageExamsState.sort === sortField) {
          manageExamsState.asc = !manageExamsState.asc;
        } else {
          manageExamsState.sort = sortField;
          manageExamsState.asc = sortField !== 'updated_at' && sortField !== 'attempt_count' && sortField !== 'question_count';
        }
        manageExamsState.page = 1;
        renderManageExams();
      }
    });
  });

  // Tab 1: My Exams toolbar & pagination listeners
  const myExamsSearchEl = document.getElementById('myExamsSearch');
  if (myExamsSearchEl) {
    myExamsSearchEl.addEventListener('input', () => {
      myExamsState.q = myExamsSearchEl.value;
      myExamsState.page = 1;
      renderMyExams();
    });
  }
  const myExamsExamStatusEl = document.getElementById('myExamsExamStatusFilter');
  if (myExamsExamStatusEl) {
    myExamsExamStatusEl.value = myExamsState.examStatus;
    myExamsExamStatusEl.addEventListener('change', () => {
      myExamsState.examStatus = myExamsExamStatusEl.value;
      myExamsState.page = 1;
      renderMyExams();
    });
  }
  const myExamsStatusEl = document.getElementById('myExamsStatusFilter');
  if (myExamsStatusEl) {
    myExamsStatusEl.value = myExamsState.status;
    myExamsStatusEl.addEventListener('change', () => {
      myExamsState.status = myExamsStatusEl.value;
      myExamsState.page = 1;
      renderMyExams();
    });
  }
  const myExamsViewListBtn = document.getElementById('myExamsViewListBtn');
  const myExamsViewCardBtn = document.getElementById('myExamsViewCardBtn');
  if (myExamsViewListBtn) {
    myExamsViewListBtn.addEventListener('click', () => {
      myExamsState.view = 'list';
      try { localStorage.setItem('onlineExamMyExamsView', 'list'); } catch (e) {}
      renderMyExams();
    });
  }
  if (myExamsViewCardBtn) {
    myExamsViewCardBtn.addEventListener('click', () => {
      myExamsState.view = 'card';
      try { localStorage.setItem('onlineExamMyExamsView', 'card'); } catch (e) {}
      renderMyExams();
    });
  }
  const myExamsSortEl = document.getElementById('myExamsSort');
  if (myExamsSortEl) {
    myExamsSortEl.addEventListener('change', () => {
      myExamsState.sort = myExamsSortEl.value;
      myExamsState.colSort = '';
      myExamsState.page = 1;
      renderMyExams();
    });
  }
  const myExamsPageSizeEl = document.getElementById('myExamsPageSize');
  if (myExamsPageSizeEl) {
    myExamsPageSizeEl.addEventListener('change', () => {
      myExamsState.limit = Number(myExamsPageSizeEl.value) || 10;
      myExamsState.page = 1;
      renderMyExams();
    });
  }
  const myExamsPrevBtn = document.getElementById('myExamsPrev');
  if (myExamsPrevBtn) {
    myExamsPrevBtn.addEventListener('click', () => {
      if (myExamsState.page > 1) {
        myExamsState.page--;
        renderMyExams();
      }
    });
  }
  const myExamsNextBtn = document.getElementById('myExamsNext');
  if (myExamsNextBtn) {
    myExamsNextBtn.addEventListener('click', () => {
      myExamsState.page++;
      renderMyExams();
    });
  }

  // Tab 2: Scores toolbar & pagination listeners
  const scoresCompletionEl = document.getElementById('scoresCompletionFilter');
  if (scoresCompletionEl) {
    scoresCompletionEl.addEventListener('change', () => {
      scoresState.completion = scoresCompletionEl.value || 'completed';
      scoresState.page = 1;
      renderScores();
    });
  }
  const scoresExamStatusEl = document.getElementById('scoresExamStatusFilter');
  if (scoresExamStatusEl) {
    scoresExamStatusEl.addEventListener('change', () => {
      scoresState.examStatus = scoresExamStatusEl.value || 'all';
      scoresState.page = 1;
      renderSummaryExamFilter();
      renderScores();
    });
  }
  const scoresOwnerEl = document.getElementById('scoresOwnerFilter');
  if (scoresOwnerEl) {
    scoresOwnerEl.addEventListener('change', () => {
      scoresState.owner = scoresOwnerEl.value || '';
      scoresState.page = 1;
      renderSummaryExamFilter();
      renderScores();
    });
  }
  const scoresPresetEl = document.getElementById('scoresPresetFilter');
  if (scoresPresetEl) {
    scoresPresetEl.addEventListener('change', () => {
      scoresState.preset = scoresPresetEl.value || 'all';
      scoresState.page = 1;
      renderScores();
    });
  }
  const scoresSearchEl = document.getElementById('scoresSearch');
  if (scoresSearchEl) {
    scoresSearchEl.addEventListener('input', () => {
      scoresState.q = scoresSearchEl.value;
      scoresState.page = 1;
      renderScores();
    });
  }
  ['summaryExamId', 'summaryFromDate', 'summaryToDate'].forEach(id => {
    const el = document.getElementById(id);
    if (el) {
      el.addEventListener('change', () => {
        scoresState.page = 1;
        renderScores();
      });
    }
  });
  const scoresPageSizeEl = document.getElementById('scoresPageSize');
  if (scoresPageSizeEl) {
    scoresPageSizeEl.addEventListener('change', () => {
      scoresState.limit = Number(scoresPageSizeEl.value) || 10;
      scoresState.page = 1;
      renderScores();
    });
  }
  const scoresPrevBtn = document.getElementById('scoresPrev');
  if (scoresPrevBtn) {
    scoresPrevBtn.addEventListener('click', () => {
      if (scoresState.page > 1) {
        scoresState.page--;
        renderScores();
      }
    });
  }
  const scoresNextBtn = document.getElementById('scoresNext');
  if (scoresNextBtn) {
    scoresNextBtn.addEventListener('click', () => {
      scoresState.page++;
      renderScores();
    });
  }

  // Tab 3: Manage Exams toolbar, pagination & collapsible create panel listeners
  const toggleCreateExamBtn = document.getElementById('toggleCreateExamBtn');
  if (toggleCreateExamBtn) {
    toggleCreateExamBtn.addEventListener('click', () => {
      const panel = document.getElementById('createExamPanel');
      const isHidden = panel ? panel.classList.contains('hidden') : true;
      setCreateExamPanelExpanded(isHidden);
    });
  }
  const manageExamsSearchEl = document.getElementById('manageExamsSearch');
  if (manageExamsSearchEl) {
    manageExamsSearchEl.addEventListener('input', () => {
      manageExamsState.q = manageExamsSearchEl.value;
      manageExamsState.page = 1;
      renderManageExams();
    });
  }
  const manageExamsStatusEl = document.getElementById('manageExamsStatusFilter');
  if (manageExamsStatusEl) {
    manageExamsStatusEl.value = manageExamsState.status;
    manageExamsStatusEl.addEventListener('change', () => {
      manageExamsState.status = manageExamsStatusEl.value;
      manageExamsState.page = 1;
      renderManageExams();
    });
  }
  const manageExamsPageSizeEl = document.getElementById('manageExamsPageSize');
  if (manageExamsPageSizeEl) {
    manageExamsPageSizeEl.addEventListener('change', () => {
      manageExamsState.limit = Number(manageExamsPageSizeEl.value) || 10;
      manageExamsState.page = 1;
      renderManageExams();
    });
  }
  const manageExamsPrevBtn = document.getElementById('manageExamsPrev');
  if (manageExamsPrevBtn) {
    manageExamsPrevBtn.addEventListener('click', () => {
      if (manageExamsState.page > 1) {
        manageExamsState.page--;
        renderManageExams();
      }
    });
  }
  const manageExamsNextBtn = document.getElementById('manageExamsNext');
  if (manageExamsNextBtn) {
    manageExamsNextBtn.addEventListener('click', () => {
      manageExamsState.page++;
      renderManageExams();
    });
  }

  const closeRefDocsModalBtn = document.getElementById('closeRefDocsModalBtn');
  if (closeRefDocsModalBtn) {
    closeRefDocsModalBtn.addEventListener('click', () => {
      document.getElementById('refDocsModal').classList.add('hidden');
    });
  }

  function escapeHtml(str) {
    return String(str || '').replace(/[&<>"']/g, s => ({
      '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
    }[s]));
  }

  init();
})();
