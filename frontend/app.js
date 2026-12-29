const MAIN_CATEGORIES = [
  { id: 'all', label: 'All', icon: '🌐' },
  { id: 'Series', label: 'Series', icon: '📺' },
  { id: 'Movie', label: 'Movies', icon: '🎬' },
  { id: 'Animation', label: 'Anime', icon: '⚡' },
];

const SUBCATEGORIES = {
  Series: [
    { id: 'all', label: 'All Series' },
    { id: 'cdrama', label: 'Chinese Drama' },
    { id: 'kdrama', label: 'Korean Drama' },
    { id: 'wseries', label: 'Western Series' },
    { id: 'iseries', label: 'Indian Series' },
  ],
  Movie: [
    { id: 'all', label: 'All Movies' },
    {
      id: 'northindian',
      label: 'North Indian Movies',
      children: [
        { id: 'northindian', label: 'All North Indian' },
        { id: 'hindi', label: 'Hindi Movies' },
        { id: 'gujarati', label: 'Gujarati Movies' },
        { id: 'bengali', label: 'Bengali Movies' },
        { id: 'marathi', label: 'Marathi Movies' },
      ],
    },
    {
      id: 'southindian',
      label: 'South Indian Movies',
      children: [
        { id: 'southindian', label: 'All South Indian' },
        { id: 'tamil', label: 'Tamil Movies' },
        { id: 'malayalam', label: 'Malayalam Movies' },
        { id: 'telugu', label: 'Telugu Movies' },
        { id: 'kannada', label: 'Kannada Movies' },
      ],
    },
    { id: 'cmovies', label: 'Chinese Movies' },
    { id: 'kmovies', label: 'Korean Movies' },
    { id: 'hollywood', label: 'Hollywood' },
  ],
  Animation: [
    { id: 'all', label: 'All Anime' },
    { id: 'donghua', label: 'Chinese Donghua' },
    { id: 'anime', label: 'Japanese Anime' },
    { id: 'cartoons', label: 'Western Cartoons' },
  ],
};

const TMDB_KEY_STORAGE = 'worldpick_tmdb_key';

const state = {
  categories: MAIN_CATEGORIES,
  items: [],
  counts: { all: 0, Series: 0, Movie: 0, Animation: 0 },
  genres: [],
  total: 0,
  totalPages: 1,
  category: 'all',
  subCategory: 'all',
  genre: 'all',
  year: 'all',
  imdbRange: 'all',
  search: '',
  sort: 'default',
  latestOnly: false,
  page: 1,
  isLoading: false,
  tmdbKey: localStorage.getItem(TMDB_KEY_STORAGE) || '',
  tmdbActive: false,
};

const els = {
  categoryDropdown: document.getElementById('categoryDropdown'),
  categoryMenuBtn: document.getElementById('categoryMenuBtn'),
  categoryBtnLabel: document.getElementById('categoryBtnLabel'),
  categoryMenu: document.getElementById('categoryMenu'),
  minRatingSelect: document.getElementById('minRatingSelect'),
  genreSelect: document.getElementById('genreSelect'),
  yearSelect: document.getElementById('yearSelect'),
  searchInput: document.getElementById('searchInput'),
  sortSelect: document.getElementById('sortSelect'),
  resultCount: document.getElementById('resultCount'),
  catalogGrid: document.getElementById('catalogGrid'),
  paginationBar: document.getElementById('paginationBar'),
  emptyState: document.getElementById('emptyState'),
  resetFiltersBtn: document.getElementById('resetFiltersBtn'),
  tmdbKeyBtn: document.getElementById('tmdbKeyBtn'),
  latestReleasesBtn: document.getElementById('latestReleasesBtn'),
  detailModal: document.getElementById('detailModal'),
  modalBackdrop: document.getElementById('modalBackdrop'),
  modalContent: document.getElementById('modalContent'),
  toast: document.getElementById('toast'),
};

function formatReleaseDate(dateStr) {
  if (!dateStr || typeof dateStr !== 'string') return '';
  const trimmed = dateStr.trim();
  if (/^\d{4}-\d{2}-\d{2}$/.test(trimmed)) {
    const dt = new Date(`${trimmed}T00:00:00`);
    if (!Number.isNaN(dt.getTime())) {
      return dt.toLocaleDateString('en-US', { month: 'short', day: 'numeric', year: 'numeric' });
    }
  }
  if (/^\d{4}-\d{2}$/.test(trimmed)) {
    const dt = new Date(`${trimmed}-01T00:00:00`);
    if (!Number.isNaN(dt.getTime())) {
      return dt.toLocaleDateString('en-US', { month: 'short', year: 'numeric' });
    }
  }
  return '';
}

function showToast(message) {
  els.toast.textContent = message;
  els.toast.classList.remove('hidden');
  clearTimeout(showToast.timer);
  showToast.timer = setTimeout(() => {
    els.toast.classList.add('hidden');
  }, 2600);
}

let catalogAbortController = null;

async function fetchCatalogFromBackend(loadMore = false) {
  if (catalogAbortController) {
    catalogAbortController.abort();
  }
  catalogAbortController = new AbortController();
  const { signal } = catalogAbortController;

  state.isLoading = true;
  els.resultCount.textContent = 'Loading...';

  const params = new URLSearchParams({
    category: state.category,
    sub: state.subCategory,
    genre: state.genre,
    year: state.year,
    imdb: state.imdbRange,
    q: state.search.trim(),
    sort: state.sort,
    page: String(state.page),
  });
  if (loadMore) params.set('loadMore', 'true');
  if (state.latestOnly) params.set('latest', 'true');

  const headers = {};
  if (state.tmdbKey) {
    headers['X-TMDB-Key'] = state.tmdbKey;
  }

  try {
    const res = await fetch(`/api/catalog?${params.toString()}`, { headers, signal });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const data = await res.json();

    state.items = data.items || [];
    state.total = data.total ?? state.items.length;
    state.page = data.page || 1;
    state.totalPages = data.totalPages || 1;
    state.counts = data.counts || state.counts;
    state.genres = data.genres || [];
    state.tmdbActive = Boolean(data.tmdbActive);
    els.tmdbKeyBtn.classList.toggle('active', state.tmdbActive);
  } catch (err) {
    if (err && err.name === 'AbortError') return;
    showToast('Failed to fetch filtered catalog from Java backend');
  } finally {
    state.isLoading = false;
  }

  populateGenreFilter();
  renderCategoryMenu();
  renderCatalog();
}

function closeCategoryMenu() {
  els.categoryMenu.classList.add('hidden');
  els.categoryMenuBtn.setAttribute('aria-expanded', 'false');
}

function toggleCategoryMenu() {
  const isOpen = !els.categoryMenu.classList.contains('hidden');
  if (isOpen) closeCategoryMenu();
  else {
    els.categoryMenu.classList.remove('hidden');
    els.categoryMenuBtn.setAttribute('aria-expanded', 'true');
  }
}

function findActiveSub(subs, subId) {
  if (!subs || subId === 'all') return null;
  for (const s of subs) {
    if (s.id === subId) return s;
    if (Array.isArray(s.children)) {
      const child = s.children.find((c) => c.id === subId);
      if (child) return child;
    }
  }
  return null;
}

function renderCategoryMenu() {
  const activeCat = state.categories.find((c) => c.id === state.category) || MAIN_CATEGORIES[0];
  const subs = SUBCATEGORIES[state.category];
  const activeSub = findActiveSub(subs, state.subCategory);

  els.categoryBtnLabel.textContent = activeSub
    ? `${activeCat.icon} ${activeCat.label} · ${activeSub.label}`
    : `${activeCat.icon} Category: ${activeCat.label}`;

  els.categoryMenu.innerHTML = state.categories
    .map((cat) => {
      const catSubs = SUBCATEGORIES[cat.id];
      const hasSubs = Array.isArray(catSubs);

      return `
      <div class="category-item-wrap" data-wrap="${cat.id}">
        <button
          class="category-option ${state.category === cat.id ? 'active' : ''}"
          data-category="${cat.id}"
          role="menuitem"
          aria-haspopup="${hasSubs ? 'menu' : 'false'}"
          type="button"
        >
          <span class="category-option-left">
            <span>${cat.icon}</span>
            <span>${cat.label}</span>
          </span>
          ${hasSubs ? '<span class="category-option-count">▸</span>' : ''}
        </button>
        ${
          hasSubs
            ? `<div class="category-submenu" role="menu" aria-label="${cat.label} subcategories">
                ${catSubs
                  .map((sub) => {
                    const hasChildren = Array.isArray(sub.children);
                    const isSubActive = state.category === cat.id && (
                      state.subCategory === sub.id ||
                      (hasChildren && sub.children.some((c) => c.id === state.subCategory))
                    );
                    if (!hasChildren) {
                      return `
                  <button
                    class="category-option ${isSubActive ? 'active' : ''}"
                    data-parent="${cat.id}"
                    data-sub="${sub.id}"
                    role="menuitem"
                    type="button"
                  >
                    <span>${sub.label}</span>
                  </button>`;
                    }
                    return `
                  <div class="category-item-wrap">
                    <button
                      class="category-option ${isSubActive ? 'active' : ''}"
                      data-parent="${cat.id}"
                      data-sub="${sub.id}"
                      data-has-children="true"
                      role="menuitem"
                      aria-haspopup="menu"
                      type="button"
                    >
                      <span>${sub.label}</span>
                      <span class="category-option-count">▸</span>
                    </button>
                    <div class="category-submenu" role="menu" aria-label="${sub.label} languages">
                      ${sub.children
                        .map(
                          (child) => `
                        <button
                          class="category-option ${state.category === cat.id && state.subCategory === child.id ? 'active' : ''}"
                          data-parent="${cat.id}"
                          data-sub="${child.id}"
                          role="menuitem"
                          type="button"
                        >
                          <span>${child.label}</span>
                        </button>`
                        )
                        .join('')}
                    </div>
                  </div>`;
                  })
                  .join('')}
              </div>`
            : ''
        }
      </div>
    `;
    })
    .join('');

  els.categoryMenu.querySelectorAll('.category-option[data-category]').forEach((btn) => {
    btn.addEventListener('click', (e) => {
      const catId = btn.dataset.category;
      if (SUBCATEGORIES[catId]) {
        e.stopPropagation();
        const wrap = btn.closest('.category-item-wrap');
        const wasOpen = wrap.classList.contains('open');
        els.categoryMenu.querySelectorAll('.category-item-wrap').forEach((w) => w.classList.remove('open'));
        if (!wasOpen) wrap.classList.add('open');
        return;
      }
      state.category = catId;
      state.subCategory = 'all';
      state.page = 1;
      closeCategoryMenu();
      fetchCatalogFromBackend();
    });
  });

  els.categoryMenu.querySelectorAll('.category-option[data-sub]').forEach((subBtn) => {
    subBtn.addEventListener('click', (e) => {
      e.stopPropagation();
      if (subBtn.dataset.hasChildren === 'true') {
        const wrap = subBtn.closest('.category-item-wrap');
        const wasOpen = wrap.classList.contains('open');
        subBtn.closest('.category-submenu').querySelectorAll('.category-item-wrap').forEach((w) => w.classList.remove('open'));
        if (!wasOpen) wrap.classList.add('open');
        return;
      }
      state.category = subBtn.dataset.parent;
      state.subCategory = subBtn.dataset.sub;
      state.page = 1;
      closeCategoryMenu();
      fetchCatalogFromBackend();
    });
  });
}

function renderPagination() {
  if (state.total === 0) {
    els.paginationBar.classList.add('hidden');
    els.paginationBar.innerHTML = '';
    return;
  }

  const totalPages = Math.max(1, state.totalPages);
  const buttons = [];
  buttons.push(`<button class="page-btn" data-page="${state.page - 1}" ${state.page === 1 ? 'disabled' : ''} type="button">← Prev</button>`);

  const windowStart = Math.max(1, state.page - 2);
  const windowEnd = Math.min(totalPages, state.page + 3);

  if (windowStart > 1) {
    buttons.push(`<button class="page-btn" data-page="1" type="button">1</button>`);
    if (windowStart > 2) {
      buttons.push(`<span class="page-ellipsis" style="padding:0 4px; color:var(--text-muted);">…</span>`);
    }
  }

  for (let p = windowStart; p <= windowEnd; p++) {
    buttons.push(`<button class="page-btn ${p === state.page ? 'active' : ''}" data-page="${p}" type="button">${p}</button>`);
  }

  if (windowEnd < totalPages) {
    if (windowEnd < totalPages - 1) {
      buttons.push(`<span class="page-ellipsis" style="padding:0 4px; color:var(--text-muted);">…</span>`);
    }
    buttons.push(`<button class="page-btn" data-page="${totalPages}" type="button">${totalPages}</button>`);
  }

  buttons.push(`<button class="page-btn" id="nextPageBtn" ${state.isLoading || state.page >= totalPages ? 'disabled' : ''} type="button">${state.isLoading ? 'Loading...' : 'Next →'}</button>`);

  els.paginationBar.innerHTML = buttons.join('');
  els.paginationBar.classList.remove('hidden');

  els.paginationBar.querySelectorAll('.page-btn[data-page]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const next = Number(btn.dataset.page);
      if (next >= 1 && next <= totalPages && next !== state.page) {
        state.page = next;
        const hitLast = state.page === totalPages;
        fetchCatalogFromBackend(hitLast);
        window.scrollTo({ top: 0, behavior: 'smooth' });
      }
    });
  });

  const nextBtn = document.getElementById('nextPageBtn');
  if (nextBtn) {
    nextBtn.addEventListener('click', () => {
      if (state.page < totalPages) {
        state.page += 1;
        fetchCatalogFromBackend(false);
        window.scrollTo({ top: 0, behavior: 'smooth' });
      }
    });
  }
}

function renderCatalog() {
  els.resultCount.textContent = `${state.total} ${state.total === 1 ? 'title' : 'titles'}`;

  if (state.items.length === 0) {
    els.catalogGrid.innerHTML = '';
    els.paginationBar.classList.add('hidden');
    els.emptyState.classList.remove('hidden');
    return;
  }

  els.emptyState.classList.add('hidden');
  els.catalogGrid.innerHTML = state.items
    .map((item) => {
      const primaryGenre = (item.genres && item.genres[0]) || item.type;
      const formattedReleaseDate = formatReleaseDate(item.releaseDate);
      const releasePill =
        state.latestOnly && formattedReleaseDate
          ? `<span class="metric-pill release-date">📅 ${formattedReleaseDate}</span>`
          : '';
      const budgetPill = item.budgetM
        ? `<span class="metric-pill budget">Budget $${item.budgetM}M</span>`
        : '';
      const profitPill =
        item.profitPct !== null && item.profitPct !== undefined
          ? `<span class="metric-pill profit">Profit ${item.profitPct >= 0 ? '+' : ''}${item.profitPct}%</span>`
          : '';
      return `
        <article class="card" data-id="${item.id}" tabindex="0">
          <div class="card-poster" style="background: linear-gradient(135deg, ${item.palette[0]}, ${item.palette[1]});">
            <img
              class="card-poster-img ${item.poster ? '' : 'hidden'}"
              src="${item.poster || ''}"
              alt="${item.title} poster"
              loading="lazy"
            />
            <div class="card-poster-top">
              <span class="tag-region">${item.categoryLabel}</span>
              <span class="rating-pill">${item.rating} / 10</span>
            </div>
          </div>
          <div class="card-body">
            <h3 class="card-title">${item.title}</h3>
            <div class="card-meta">Rating ${item.rating} • ${item.year} • ${item.duration}</div>
            <div class="card-footer">
              ${
                budgetPill || profitPill
                  ? `<div class="finance-pills">${budgetPill}${profitPill}</div>`
                  : ''
              }
              <div class="card-footer-row">
                <div class="footer-left-pills">
                  <span class="metric-pill genre">${primaryGenre}</span>
                  ${releasePill}
                </div>
                ${
                  item.trailerUrl
                    ? `<a class="trailer-btn" href="${item.trailerUrl}" target="_blank" rel="noopener noreferrer" data-trailer-link="true" title="Watch Trailer">▶ Trailer</a>`
                    : `<span class="trailer-btn unavailable" data-trailer-link="true" title="Trailer is not available">No Trailer</span>`
                }
              </div>
            </div>
          </div>
        </article>
      `;
    })
    .join('');

  renderPagination();

  els.catalogGrid.querySelectorAll('.card').forEach((card) => {
    card.addEventListener('click', (e) => {
      if (e.target.closest('[data-trailer-link]')) return;
      openModal(card.dataset.id);
    });
    card.addEventListener('keydown', (e) => {
      if (e.key === 'Enter' || e.key === ' ') {
        e.preventDefault();
        openModal(card.dataset.id);
      }
    });
  });
}

function openModal(id) {
  const item = state.items.find((i) => i.id === id);
  if (!item) return;

  const topReviews = (item.reviews || []).slice(0, 5);

  els.modalContent.innerHTML = `
    <div class="modal-banner" style="background: linear-gradient(135deg, ${item.palette[0]}, ${item.palette[1]});">
      <div style="display:flex; gap:16px; align-items:center; flex-wrap:wrap;">
        <img
          class="${item.poster ? '' : 'hidden'}"
          src="${item.poster || ''}"
          alt="${item.title} poster"
          style="width:110px; height:76px; object-fit:cover; border-radius:12px; border:1px solid rgba(255,255,255,0.22);"
        />
        <div>
          <div class="hero-badge">${item.categoryLabel} • ${item.rating} / 10 • ${item.source}</div>
          <h2 id="modalTitle">${item.title}</h2>
          <div style="opacity: 0.85; font-size: 0.95rem; margin-top: 4px;">${item.originalTitle} • ${item.language}</div>
        </div>
      </div>
      <button class="modal-close" id="modalCloseBtn" type="button" aria-label="Close">✕</button>
    </div>
    <div class="modal-body">
      <div class="chip-row">
        <span class="chip">${item.rating} / 10</span>
        ${item.budgetM ? `<span class="chip">Budget $${item.budgetM}M</span>` : ''}
        ${item.profitPct !== null && item.profitPct !== undefined ? `<span class="chip">Profit ${item.profitPct >= 0 ? '+' : ''}${item.profitPct}%</span>` : ''}
        ${item.boxOfficeM ? `<span class="chip">Box Office $${item.boxOfficeM}M</span>` : ''}
        <span class="chip">${item.type}</span>
        <span class="chip">${item.year}</span>
        <span class="chip">${item.duration}</span>
        <span class="chip">${item.source}</span>
      </div>
      <p>${item.synopsis}</p>
      <div>
        <strong style="font-size: 0.86rem; color: var(--text-muted);">Genres:</strong>
        <div class="chip-row" style="margin-top: 8px;">
          ${item.genres.map((g) => `<span class="chip">${g}</span>`).join('')}
        </div>
      </div>

      ${
        topReviews.length > 0
          ? `
      <div class="review-section">
        <strong style="font-size: 0.92rem;">Top ${topReviews.length} Live Reviews</strong>
        <div class="review-list">
          ${topReviews
            .map(
              (r) => `
            <div class="review-item">
              <div class="review-item-head">
                <span>${r.author}</span>
                <span class="review-score">★ ${r.score}</span>
              </div>
              <p style="color: var(--text-muted);">${r.comment}</p>
            </div>
          `
            )
            .join('')}
        </div>
      </div>`
          : ''
      }

      <div class="modal-actions">
        ${
          item.trailerUrl
            ? `<a class="btn btn-primary" href="${item.trailerUrl}" target="_blank" rel="noopener noreferrer">▶ Watch Trailer</a>`
            : `<span class="chip">Trailer Not Available</span>`
        }
      </div>
    </div>
  `;

  els.detailModal.classList.remove('hidden');
  document.getElementById('modalCloseBtn').addEventListener('click', closeModal);
}

function closeModal() {
  els.detailModal.classList.add('hidden');
}

function populateGenreFilter() {
  const current = state.genre;
  els.genreSelect.innerHTML =
    '<option value="all">All Genres</option>' +
    state.genres.map((g) => `<option value="${g}">${g}</option>`).join('');
  els.genreSelect.value = state.genres.includes(current) ? current : 'all';
  refreshCustomSelects();
}

function bindEvents() {
  const searchIconBtn = document.getElementById('searchIconBtn');
  if (searchIconBtn) {
    searchIconBtn.addEventListener('click', () => {
      els.searchInput.focus();
      if (els.searchInput.value.trim()) {
        state.search = els.searchInput.value;
        state.page = 1;
        fetchCatalogFromBackend();
      }
    });
  }

  let searchTimer;
  els.searchInput.addEventListener('input', (e) => {
    state.search = e.target.value;
    state.page = 1;
    clearTimeout(searchTimer);
    searchTimer = setTimeout(() => fetchCatalogFromBackend(), 220);
  });

  els.searchInput.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      clearTimeout(searchTimer);
      state.search = els.searchInput.value;
      state.page = 1;
      els.searchInput.blur();
      setTimeout(() => {
        if (document.activeElement === els.searchInput) {
          els.searchInput.blur();
        }
      }, 0);
      fetchCatalogFromBackend();
    }
  });

  els.minRatingSelect.addEventListener('change', (e) => {
    state.imdbRange = e.target.value;
    state.page = 1;
    fetchCatalogFromBackend();
  });

  els.genreSelect.addEventListener('change', (e) => {
    state.genre = e.target.value;
    state.page = 1;
    fetchCatalogFromBackend();
  });

  els.yearSelect.addEventListener('change', (e) => {
    state.year = e.target.value;
    state.page = 1;
    fetchCatalogFromBackend();
  });

  els.sortSelect.addEventListener('change', (e) => {
    state.sort = e.target.value;
    state.page = 1;
    fetchCatalogFromBackend();
  });

  els.tmdbKeyBtn.addEventListener('click', () => {
    const entered = window.prompt(
      'Paste your free TMDB API Key (v3) or Read Access Token (v4) to load real Movie Budgets, Profit %, and Live Reviews (leave empty to clear):',
      state.tmdbKey || ''
    );
    if (entered === null) return;
    state.tmdbKey = entered.trim();
    if (state.tmdbKey) {
      localStorage.setItem(TMDB_KEY_STORAGE, state.tmdbKey);
      showToast('TMDB key saved—loading live data via Java backend...');
    } else {
      localStorage.removeItem(TMDB_KEY_STORAGE);
      showToast('TMDB key cleared—using keyless APIs.');
    }
    state.page = 1;
    fetchCatalogFromBackend();
  });

  if (els.latestReleasesBtn) {
    els.latestReleasesBtn.addEventListener('click', () => {
      state.latestOnly = !state.latestOnly;
      state.page = 1;
      els.latestReleasesBtn.classList.toggle('active', state.latestOnly);
      syncLatestFilterControls();
      fetchCatalogFromBackend();
    });
  }

  els.resetFiltersBtn.addEventListener('click', () => {
    state.category = 'all';
    state.subCategory = 'all';
    state.genre = 'all';
    state.year = 'all';
    state.imdbRange = 'all';
    state.search = '';
    state.sort = 'default';
    state.latestOnly = false;
    state.page = 1;
    els.searchInput.value = '';
    els.minRatingSelect.value = 'all';
    els.genreSelect.value = 'all';
    els.yearSelect.value = 'all';
    els.sortSelect.value = 'default';
    if (els.latestReleasesBtn) els.latestReleasesBtn.classList.remove('active');
    syncLatestFilterControls();
    refreshCustomSelects();
    fetchCatalogFromBackend();
  });

  els.categoryMenuBtn.addEventListener('click', (e) => {
    e.stopPropagation();
    toggleCategoryMenu();
  });

  document.addEventListener('click', (e) => {
    if (!els.categoryDropdown.contains(e.target)) {
      closeCategoryMenu();
    }
    if (!e.target.closest('.custom-select')) {
      closeAllCustomSelects();
    }
  });

  els.modalBackdrop.addEventListener('click', closeModal);
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') {
      closeCategoryMenu();
      closeAllCustomSelects();
      if (!els.detailModal.classList.contains('hidden')) {
        closeModal();
      }
    }
  });
}

const customSelectRegistry = [];

function closeAllCustomSelects(exceptWrap = null) {
  customSelectRegistry.forEach(({ wrap, menu, btn }) => {
    if (wrap !== exceptWrap) {
      menu.classList.add('hidden');
      btn.setAttribute('aria-expanded', 'false');
    }
  });
}

function refreshCustomSelects() {
  customSelectRegistry.forEach(({ select, btn, labelSpan, menu }) => {
    const selectedOpt = select.options[select.selectedIndex] || select.options[0];
    labelSpan.textContent = selectedOpt ? selectedOpt.textContent : '';
    btn.disabled = select.disabled;
    menu.innerHTML = [...select.options]
      .map(
        (opt) => `
        <button
          class="category-option ${opt.value === select.value ? 'active' : ''}"
          data-val="${opt.value}"
          role="option"
          aria-selected="${opt.value === select.value}"
          type="button"
        >
          <span>${opt.textContent}</span>
        </button>`
      )
      .join('');
    menu.querySelectorAll('.category-option').forEach((optBtn) => {
      optBtn.addEventListener('click', (e) => {
        e.stopPropagation();
        select.value = optBtn.dataset.val;
        select.dispatchEvent(new Event('change'));
        closeAllCustomSelects();
        refreshCustomSelects();
      });
    });
  });
}

function initCustomSelects() {
  [els.minRatingSelect, els.genreSelect, els.yearSelect, els.sortSelect].forEach((select) => {
    if (!select || select.dataset.customized) return;
    select.dataset.customized = 'true';
    const wrap = document.createElement('div');
    wrap.className = 'custom-select';
    select.parentNode.insertBefore(wrap, select);
    wrap.appendChild(select);
    select.classList.add('custom-select-native');
    select.tabIndex = -1;

    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'btn btn-ghost custom-select-btn';
    btn.setAttribute('aria-haspopup', 'listbox');
    btn.setAttribute('aria-expanded', 'false');

    const labelSpan = document.createElement('span');
    const caret = document.createElement('span');
    caret.className = 'caret';
    caret.setAttribute('aria-hidden', 'true');
    caret.textContent = '▾';
    btn.append(labelSpan, caret);

    const menu = document.createElement('div');
    menu.className = 'custom-select-menu hidden';
    menu.setAttribute('role', 'listbox');

    wrap.append(btn, menu);

    btn.addEventListener('click', (e) => {
      e.stopPropagation();
      if (btn.disabled) return;
      const isOpen = !menu.classList.contains('hidden');
      closeCategoryMenu();
      closeAllCustomSelects(wrap);
      menu.classList.toggle('hidden', isOpen);
      btn.setAttribute('aria-expanded', String(!isOpen));
    });

    customSelectRegistry.push({ select, wrap, btn, labelSpan, menu });
  });
  refreshCustomSelects();
}

function syncLatestFilterControls() {
  const disabled = state.latestOnly;
  els.yearSelect.disabled = disabled;
  els.minRatingSelect.disabled = disabled;
  if (disabled) {
    state.year = 'all';
    state.imdbRange = 'all';
    els.yearSelect.value = 'all';
    els.minRatingSelect.value = 'all';
  }
  refreshCustomSelects();
}

function init() {
  initCustomSelects();
  bindEvents();
  fetchCatalogFromBackend();
}

init();
