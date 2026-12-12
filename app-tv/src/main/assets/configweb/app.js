(function () {
  'use strict';

  var SESSION_HEADER = 'X-Infusion-Session';

  var ROW = {
    addon: 'addon',
    catalogDiscover: 'catalog_discover',
    installedOrder: 'installed_order',
    catalogOrder: 'catalog_order',
    widget: 'widget',
    widgetOrder: 'widget_order',
    homeCatalog: 'home_catalog',
    homeCatalogOrder: 'home_catalog_order',
    providerHidden: 'provider_hidden',
    pack: 'pack',
    collectionRow: 'row',
    collectionRowOrder: 'row_order'
  };

  var token = null;
  var snapshot = null;
  var draftId = null;
  var operations = [];
  var original = {};

  var orderEdits = {};
  var discoverAddonScope = null;
  var collectionPageScope = null;
  var widgetAddDestination = null;
  var widgetAddKind = null;
  var widgetAddItem = null;

  var widgetAddReplaced = null;

  var addonAddReplaced = null;
  var pollTimer = null;
  var pollDelay = 400;
  var pollActive = false;
  var remainingMs = 0;
  var countdownTimer = null;
  var activeTab = 'general';
  var tabs = [];
  var ended = false;

  var el = {};

  function $(id) { return document.getElementById(id); }

  function show(node, visible) {
    if (!node) return;
    if (visible) node.removeAttribute('hidden');
    else node.setAttribute('hidden', 'hidden');
  }

  function setError(message) {
    if (!el.appError) return;
    el.appError.textContent = message || '';
    show(el.appError, !!message);
  }

  function setBanner(message) {
    if (!el.banner) return;
    el.banner.textContent = message || '';
    show(el.banner, !!message);
  }

  function api(method, path, body) {
    var init = {
      method: method,
      cache: 'no-store',
      credentials: 'omit',
      redirect: 'error',
      headers: {}
    };
    init.headers[SESSION_HEADER] = token;
    if (body !== undefined && body !== null) {
      init.headers['Content-Type'] = 'application/json';
      init.body = JSON.stringify(body);
    }
    return fetch(path, init).then(function (response) {
      return response.text().then(function (text) {
        var parsed = null;
        try { parsed = text ? JSON.parse(text) : null; } catch (e) { parsed = null; }
        return { status: response.status, body: parsed };
      });
    });
  }

  function sessionLost(status) {
    stopPolling();
    stopCountdown();
    ended = true;
    if (status === 410) {
      setError('This session ended. Start a new one on the TV.');
    } else {
      setError('This session is no longer valid. Start a new one on the TV.');
    }
    show(el.app, false);
    show(el.gate, false);
    show(el.result, false);
  }

  function handleFailure(result, fallback) {
    if (result.status === 401 || result.status === 410) {
      sessionLost(result.status);
      return true;
    }
    if (result.status === 503) {
      setError('Phone setup is not available on this TV right now. Start again on the TV.');
      return true;
    }
    if (result.status === 429) {
      setError('Too many requests. Wait a moment, then try again.');
      return true;
    }
    setError(fallback);
    return false;
  }

  function normalizeCode(raw) {
    return String(raw || '').replace(/[\s\-_]+/g, '').toUpperCase();
  }

  function tryManualCode(raw) {
    var code = normalizeCode(raw);
    if (code.length !== 32) {
      showGateError('That code is 32 characters. Check it on the TV and try again.');
      return;
    }
    token = code;
    showGateError('');
    el.gateSubmit.disabled = true;
    api('GET', '/api/session').then(function (result) {
      el.gateSubmit.disabled = false;
      if (result.status === 200) {
        enterApp();
        return;
      }
      token = null;
      if (result.status === 401 || result.status === 410) {
        showGateError('That code was not accepted. Start a new session on the TV.');
        return;
      }
      if (result.status === 503) {
        showGateError('Phone setup is not available on this TV right now.');
        return;
      }
      showGateError('The TV did not answer. Check that it is on the same network.');
    }).catch(function () {
      el.gateSubmit.disabled = false;
      token = null;
      showGateError('Could not reach the TV. Check that it is on the same network.');
    });
  }

  function showGateError(message) {
    el.gateError.textContent = message || '';
    show(el.gateError, !!message);
  }

  function enterApp() {
    show(el.gate, false);
    show(el.app, true);
    setError('');
    loadState();
  }

  function loadState() {
    return api('GET', '/api/state').then(function (result) {
      if (result.status !== 200 || !result.body || result.body.status !== 'ok') {
        if (!handleFailure(result, 'The TV could not send its settings.')) {
          setError('The TV could not send its settings.');
        }
        return;
      }
      snapshot = result.body;
      original = {};
      orderEdits = {};
      operations = [];
      collectOriginals();
      renderTabs();
      render();
      updateReview();
    }).catch(function () {
      setError('Lost the connection to the TV.');
    });
  }

  function collectOriginals() {
    (snapshot.families || []).forEach(function (family) {
      (family.groups || []).forEach(function (group) {
        (group.rows || []).forEach(function (row) {
          original[family.family + '/' + row.key] = row.value;
        });
      });
    });
  }

  function rowValue(family, row) {
    var changed = operations.filter(function (op) {
      return op.family === family && op.kind === 'set_row' && op.rowKey === row.key;
    });
    if (changed.length) return lastSetRowValue(changed[changed.length - 1]);
    return row.value;
  }

  function lastSetRowValue(op) {
    var v = op.value || {};
    if (v.kind === 'flag') return String(v.flag);
    if (v.kind === 'number') return String(v.number);
    return v.text;
  }

  function renderTabs() {
    var order = ['general', 'playback', 'home', 'ratings', 'addons', 'discover', 'content', 'collections'];
    var labels = {
      general: 'General', playback: 'Playback', home: 'Home', ratings: 'Ratings',
      addons: 'Add-ons', discover: 'Discover', content: 'Widget Builder', collections: 'Collections'
    };
    var available = {};
    (snapshot.families || []).forEach(function (f) { available[f.family] = true; });
    available.addons = true;
    available.home = true;
    available.discover = true;
    available.content = true;
    available.collections = true;
    tabs = order.filter(function (id) { return available[id]; }).map(function (id) {
      return { id: id, label: labels[id] };
    });
    if (!tabs.some(function (t) { return t.id === activeTab; })) activeTab = tabs[0].id;
    el.tabs.textContent = '';
    tabs.forEach(function (tab) {
      var button = document.createElement('button');
      button.type = 'button';
      button.textContent = tab.label;
      button.setAttribute('role', 'tab');
      button.setAttribute('aria-selected', tab.id === activeTab ? 'true' : 'false');
      button.addEventListener('click', function () {
        activeTab = tab.id;
        renderTabs();
        render();
      });
      el.tabs.appendChild(button);
    });
  }

  function render() {
    var panel = el.panels;
    panel.textContent = '';
    if (!snapshot) return;
    if (activeTab === 'addons') return renderAddons(panel);

    if (activeTab === 'discover') return renderDiscover(panel);

    if (activeTab === 'content') return renderWidgetBuilder(panel);
    if (activeTab === 'collections') return renderCollections(panel);
    var family = (snapshot.families || []).filter(function (f) { return f.family === activeTab; })[0];
    if (!family) {
      panel.appendChild(emptyLine('Nothing to configure here.'));
      return;
    }
    (family.groups || []).forEach(function (group) {
      var box = document.createElement('div');
      box.className = 'group';
      var heading = document.createElement('h3');
      heading.textContent = group.name;
      box.appendChild(heading);
      (group.rows || []).forEach(function (row) {
        box.appendChild(preferenceRow(family.family, row));
      });
      panel.appendChild(box);
    });
  }

  function isActive(family, row) {
    if (row.active === false) return false;
    if (!row.parent) return true;
    var parent = null;
    (snapshot.families || []).forEach(function (f) {
      (f.groups || []).forEach(function (g) {
        (g.rows || []).forEach(function (r) {
          if (f.family === family && r.key === row.parent) parent = r;
        });
      });
    });
    if (!parent) return true;
    return rowValue(family, parent) === 'true';
  }

  function preferenceRow(family, row) {
    var wrapper = document.createElement('div');
    wrapper.className = 'row';
    var labelBox = document.createElement('div');
    labelBox.className = 'label';
    var title = document.createElement('span');
    title.className = 'title';
    title.textContent = row.label || row.key;
    labelBox.appendChild(title);
    if (row.scope === 'device') {
      var chip = document.createElement('span');
      chip.className = 'scope-chip';
      chip.textContent = 'This TV';
      chip.title = 'Device-wide: this changes the whole TV, not one profile.';
      labelBox.appendChild(chip);
    }
    if (row.help) {
      var sub = document.createElement('span');
      sub.className = 'sub';
      sub.textContent = row.help;
      labelBox.appendChild(sub);
    }
    wrapper.appendChild(labelBox);

    if (!isActive(family, row)) {
      wrapper.className = 'row inactive';
      var note = document.createElement('span');
      note.className = 'sub';
      note.textContent = 'Off';
      wrapper.appendChild(note);
      return wrapper;
    }

    var control = document.createElement('div');
    control.className = 'control';
    var current = rowValue(family, row);

    if (row.control === 'flag') {
      var button = document.createElement('button');
      button.type = 'button';
      button.className = 'switch';
      button.setAttribute('role', 'switch');
      button.setAttribute('aria-checked', current === 'true' ? 'true' : 'false');
      button.setAttribute('aria-label', row.label || row.key);
      button.addEventListener('click', function () {
        var next = button.getAttribute('aria-checked') !== 'true';
        button.setAttribute('aria-checked', next ? 'true' : 'false');
        setRow(family, row.key, { kind: 'flag', flag: next });
        markChanged(wrapper, family, row);
        render();
      });
      control.appendChild(button);
    } else if (row.control === 'choice') {
      var select = document.createElement('select');
      select.setAttribute('aria-label', row.label || row.key);
      (row.choices || []).forEach(function (choice) {
        var option = document.createElement('option');
        option.value = choice.token;
        option.textContent = choice.label || choice.token;
        if (choice.token === current) option.selected = true;
        select.appendChild(option);
      });
      select.addEventListener('change', function () {
        setRow(family, row.key, { kind: 'text', text: select.value });
        markChanged(wrapper, family, row);
      });
      control.appendChild(select);
    } else {
      var input = document.createElement('input');
      input.type = 'number';
      input.inputMode = 'numeric';
      input.setAttribute('aria-label', row.label || row.key);
      input.value = current;
      if (typeof row.min === 'number') input.min = String(row.min);
      if (typeof row.max === 'number') input.max = String(row.max);
      input.addEventListener('change', function () {
        var raw = Number(input.value);
        if (!isFinite(raw)) return;
        setRow(family, row.key, { kind: 'number', number: Math.round(raw) });
        markChanged(wrapper, family, row);
      });
      control.appendChild(input);
    }
    wrapper.appendChild(control);
    markChanged(wrapper, family, row);
    return wrapper;
  }

  function markChanged(wrapper, family, row) {
    var dirty = rowValue(family, row) !== original[family + '/' + row.key];
    if (dirty) wrapper.classList.add('changed');
    else wrapper.classList.remove('changed');
  }

  function setRow(family, rowKey, value) {
    operations = operations.filter(function (op) {
      return !(op.family === family && op.kind === 'set_row' && op.rowKey === rowKey);
    });
    if (value.kind === 'flag') {
      if (String(value.flag) === original[family + '/' + rowKey]) { updateReview(); return; }
    } else if (value.kind === 'text') {
      if (value.text === original[family + '/' + rowKey]) { updateReview(); return; }
    } else if (value.kind === 'number') {
      if (String(value.number) === original[family + '/' + rowKey]) { updateReview(); return; }
    }
    operations.push({ family: family, kind: 'set_row', rowKey: rowKey, value: value });
    updateReview();
  }

  var ADDON_IDENTITY_PREFIX = 'sha256:';
  var ADDON_IDENTITY_HEX = 24;

  var SHA256_K = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
  ];

  function rotr32(value, bits) {
    return (value >>> bits) | (value << (32 - bits));
  }

  function utf8Bytes(text) {
    return new TextEncoder().encode(text);
  }

  function sha256Hex(text) {
    var bytes = utf8Bytes(String(text));
    var length = bytes.length;
    var padded = new Uint8Array(Math.ceil((length + 9) / 64) * 64);
    padded.set(bytes);
    padded[length] = 0x80;
    var view = new DataView(padded.buffer);
    var bitsHigh = Math.floor((length * 8) / 4294967296);
    var bitsLow = (length * 8) % 4294967296;
    view.setUint32(padded.length - 8, bitsHigh, false);
    view.setUint32(padded.length - 4, bitsLow, false);

    var h0 = 0x6a09e667;
    var h1 = 0xbb67ae85;
    var h2 = 0x3c6ef372;
    var h3 = 0xa54ff53a;
    var h4 = 0x510e527f;
    var h5 = 0x9b05688c;
    var h6 = 0x1f83d9ab;
    var h7 = 0x5be0cd19;
    var w = new Array(64);

    for (var offset = 0; offset < padded.length; offset += 64) {
      for (var i = 0; i < 16; i++) w[i] = view.getUint32(offset + i * 4, false);
      for (i = 16; i < 64; i++) {
        var s0 = rotr32(w[i - 15], 7) ^ rotr32(w[i - 15], 18) ^ (w[i - 15] >>> 3);
        var s1 = rotr32(w[i - 2], 17) ^ rotr32(w[i - 2], 19) ^ (w[i - 2] >>> 10);
        w[i] = (w[i - 16] + s0 + w[i - 7] + s1) | 0;
      }
      var a = h0;
      var b = h1;
      var c = h2;
      var d = h3;
      var e = h4;
      var f = h5;
      var g = h6;
      var h = h7;
      for (i = 0; i < 64; i++) {
        var S1 = rotr32(e, 6) ^ rotr32(e, 11) ^ rotr32(e, 25);
        var ch = (e & f) ^ (~e & g);
        var t1 = (h + S1 + ch + SHA256_K[i] + w[i]) | 0;
        var S0 = rotr32(a, 2) ^ rotr32(a, 13) ^ rotr32(a, 22);
        var maj = (a & b) ^ (a & c) ^ (b & c);
        var t2 = (S0 + maj) | 0;
        h = g;
        g = f;
        f = e;
        e = (d + t1) | 0;
        d = c;
        c = b;
        b = a;
        a = (t1 + t2) | 0;
      }
      h0 = (h0 + a) | 0;
      h1 = (h1 + b) | 0;
      h2 = (h2 + c) | 0;
      h3 = (h3 + d) | 0;
      h4 = (h4 + e) | 0;
      h5 = (h5 + f) | 0;
      h6 = (h6 + g) | 0;
      h7 = (h7 + h) | 0;
    }

    var words = [h0, h1, h2, h3, h4, h5, h6, h7];
    var hex = '';
    for (var index = 0; index < words.length; index++) {
      var word = words[index] >>> 0;
      hex += ('00000000' + word.toString(16)).slice(-8);
    }
    return hex;
  }

  function addonInstallIdentity(manifestUrl) {
    return ADDON_IDENTITY_PREFIX + sha256Hex(manifestUrl).slice(0, ADDON_IDENTITY_HEX);
  }

  function addonOrigin(text) {
    var raw = String(text || '').trim();
    if (!raw) return 'link hidden';
    try {
      var parsed = new URL(raw);
      if (!parsed.protocol || !parsed.hostname) return 'link hidden';
      return parsed.protocol + '//' + parsed.host;
    } catch (error) {
      return 'link hidden';
    }
  }

  var ADDONS_GROUP = 'Installed add-ons';
  var ADDON_QUEUE_GROUP = 'Queued installations';
  var ADDON_ADD_GROUP = 'Add an add-on';
  var ADDON_QUEUE_EMPTY = 'No add-ons are queued yet — add a manifest URL to queue an installation.';
  var ADDON_QUEUE_NOTE = 'Each queued add-on is installed only after you confirm once on the TV, and each reports its own outcome.';
  var ADDON_ALREADY_QUEUED =
    'Already queued — that manifest URL was already queued, so adding it again replaced that queued ' +
    'installation instead of queueing a second one.';

  var ADDON_MEMBERSHIP_BLOCKS_ORDER =
    'A review that queues an installation or a removal cannot also change the installed order: the order ' +
    'must name every installed add-on exactly once, which is not true of this review. Confirm this change ' +
    'first, then reorder.';

  var ADDON_ORDER_APPLIES_FIRST =
    'Your review also carries an installed order. It is applied first, so it names the add-ons installed ' +
    'now; the queued installation or removal is applied after it.';

  function renderAddons(panel) {
    var addons = snapshot.addons || [];

    var add = document.createElement('div');
    add.className = 'group';
    var addHeading = document.createElement('h3');
    addHeading.textContent = ADDON_ADD_GROUP;
    add.appendChild(addHeading);
    var form = document.createElement('div');
    form.className = 'add-form';
    var url = document.createElement('input');
    url.type = 'url';
    url.placeholder = 'https://host/manifest.json';
    url.setAttribute('aria-label', 'Add-on manifest URL');
    var submit = document.createElement('button');
    submit.type = 'button';
    submit.textContent = 'Add to queue';
    submit.addEventListener('click', function () {
      var value = url.value.trim();
      if (!value) return;
      addonAddReplaced = queueAddonInstall(value) ? value : null;
      url.value = '';
      render();
    });
    form.appendChild(url);
    form.appendChild(submit);
    add.appendChild(form);
    var note = document.createElement('p');
    note.className = 'help';
    note.textContent = 'Adding a manifest URL queues the installation. Nothing is installed until you ' +
      'review your changes and confirm once on the TV.';
    add.appendChild(note);
    if (addonAddReplaced !== null && isAddonInstallQueued(addonInstallIdentity(addonAddReplaced))) {
      var replacedNote = document.createElement('p');
      replacedNote.className = 'help';
      replacedNote.textContent = ADDON_ALREADY_QUEUED;
      add.appendChild(replacedNote);
    }
    panel.appendChild(add);

    var queue = document.createElement('div');
    queue.className = 'group';
    var queueHeading = document.createElement('h3');
    queueHeading.textContent = ADDON_QUEUE_GROUP;
    queue.appendChild(queueHeading);
    var queued = pendingAddonInstalls();
    if (!queued.length) {
      queue.appendChild(emptyLine(ADDON_QUEUE_EMPTY));
    }

    var queuedOrigins = queued.map(function (operation) { return addonOrigin(operationText(operation)); });
    var queuedOrdinals = [];
    queuedOrigins.forEach(function (origin, index) {
      var seen = 0;
      for (var previous = 0; previous <= index; previous++) {
        if (queuedOrigins[previous] === origin) seen += 1;
      }
      queuedOrdinals.push({ ordinal: seen, total: queuedOrigins.filter(function (candidate) { return candidate === origin; }).length });
    });
    queued.forEach(function (operation, index) {
      var origin = queuedOrigins[index];
      var position = queuedOrdinals[index];
      var title = 'Queued: install ' + origin + (position.total > 1 ? ' (#' + position.ordinal + ')' : '');
      var line = document.createElement('div');
      line.className = 'row';
      var labelBox = document.createElement('div');
      labelBox.className = 'label';
      var titleNode = document.createElement('span');
      titleNode.className = 'title';
      titleNode.textContent = title;
      labelBox.appendChild(titleNode);
      var sub = document.createElement('span');
      sub.className = 'sub';
      sub.textContent = 'Not installed yet — applies after you confirm on the TV.';
      labelBox.appendChild(sub);
      line.appendChild(labelBox);
      var actions = document.createElement('div');
      actions.className = 'item-actions';
      var discard = document.createElement('button');
      discard.type = 'button';
      discard.textContent = 'Discard';
      discard.setAttribute('aria-label', 'Discard the queued installation from ' + origin);
      discard.addEventListener('click', function () { discardAddonInstall(operation.targetId); });
      actions.appendChild(discard);
      line.appendChild(actions);
      queue.appendChild(line);
    });
    if (queued.length) queue.appendChild(noteLine(ADDON_QUEUE_NOTE));
    panel.appendChild(queue);

    var group = document.createElement('div');
    group.className = 'group';
    var heading = document.createElement('h3');
    heading.textContent = ADDONS_GROUP;
    group.appendChild(heading);
    var hint = document.createElement('p');
    hint.className = 'help';
    hint.textContent = 'Position 1 is highest priority. Change an add-on\u2019s priority with Up or Down, ' +
      'then review the change on the TV.';
    group.appendChild(hint);

    if (!addons.length) group.appendChild(emptyLine('No add-ons are installed.'));

    var items = addons.map(function (addon) {
      return { id: addon.addonId, label: addon.name || addon.addonId, addon: addon };
    });
    var ordered = completeOrder(items, 'addons|installed');
    var membershipQueued = queuedAddonMembership();
    var reorderable = ordered.length > 1;
    var byId = {};
    items.forEach(function (item) { byId[item.id] = item; });
    ordered.forEach(function (id, index) {
      var item = byId[id] || { id: id, label: id, addon: { addonId: id } };
      group.appendChild(installedAddonRow(item, index, ordered, reorderable, membershipQueued));
    });
    if (addons.length === 1) {
      group.appendChild(emptyLine('A single add-on has no installed order to change.'));
    }
    if (membershipQueued) {
      group.appendChild(noteLine(
        pendingInstalledOrder() ? ADDON_ORDER_APPLIES_FIRST : ADDON_MEMBERSHIP_BLOCKS_ORDER
      ));
    }
    panel.appendChild(group);
  }

  function noteLine(text) {
    var line = document.createElement('p');
    line.className = 'help';
    line.textContent = text;
    return line;
  }

  function operationText(operation) {
    return operation && operation.value && operation.value.kind === 'text' ? operation.value.text : '';
  }

  function pendingAddonInstalls() {
    return operations.filter(function (op) {
      return op.family === 'addons' && op.kind === 'add' && op.rowKey === ROW.addon;
    });
  }

  function isAddonInstallQueued(identity) {
    return pendingAddonInstalls().some(function (op) { return op.targetId === identity; });
  }

  function queueAddonInstall(manifestUrl) {
    var identity = addonInstallIdentity(manifestUrl);
    var replaced = isAddonInstallQueued(identity);
    addItem({
      family: 'addons',
      kind: 'add',
      rowKey: ROW.addon,
      targetId: identity,
      value: { kind: 'text', text: manifestUrl }
    });
    return replaced;
  }

  function discardAddonInstall(identity) {
    operations = operations.filter(function (op) {
      return !(op.family === 'addons' && op.kind === 'add' && op.rowKey === ROW.addon &&
        op.targetId === identity);
    });
    addonAddReplaced = null;
    updateReview();
    render();
  }

  function queuedAddonMembership() {
    var found = null;
    operations.forEach(function (op) {
      if (op.family !== 'addons' || op.rowKey !== ROW.addon) return;
      if (op.kind === 'add') found = 'add';
      else if (op.kind === 'remove') found = 'remove';
    });
    return found;
  }

  function pendingInstalledOrder() {
    return operations.some(function (op) {
      return op.family === 'addons' && op.kind === 'reorder' && op.rowKey === ROW.installedOrder;
    });
  }

  function installedAddonRow(item, index, ordered, reorderable, membershipQueued) {
    var addon = item.addon || {};
    var addonId = addon.addonId || item.id;
    var row = document.createElement('div');
    row.className = 'row';
    var labelBox = document.createElement('div');
    labelBox.className = 'label';
    var title = document.createElement('span');
    title.className = 'title';
    title.textContent = (index + 1) + '. ' + item.label;
    labelBox.appendChild(title);
    var sub = document.createElement('span');
    sub.className = 'sub';

    sub.textContent = (addon.origin || 'link hidden') + (addon.enabled === false ? ' · disabled' : '');
    labelBox.appendChild(sub);

    var queued = queuedAddonLifecycle(addonId);
    var enabled = queued === 'enable' || queued === 'disable' ? queued === 'enable' : addon.enabled !== false;
    if (queued) {
      var queuedNote = document.createElement('span');
      queuedNote.className = 'sub';
      queuedNote.textContent = queued === 'remove'
        ? 'Queued: removal — applies after you confirm on the TV.'
        : 'Queued: ' + (enabled ? 'enabled' : 'disabled') + ' — applies after you confirm on the TV.';
      labelBox.appendChild(queuedNote);
    }
    row.appendChild(labelBox);

    var actions = document.createElement('div');
    actions.className = 'item-actions';

    if (reorderable && !membershipQueued) {
      var up = document.createElement('button');
      up.type = 'button';
      up.textContent = 'Up';
      up.disabled = index === 0;
      up.addEventListener('click', function () {
        move('addons', ROW.installedOrder, ordered, index, -1, 'addons|installed');
      });
      var down = document.createElement('button');
      down.type = 'button';
      down.textContent = 'Down';
      down.disabled = index === ordered.length - 1;
      down.addEventListener('click', function () {
        move('addons', ROW.installedOrder, ordered, index, 1, 'addons|installed');
      });
      actions.appendChild(up);
      actions.appendChild(down);
    }

    var toggle = document.createElement('button');
    toggle.type = 'button';
    toggle.textContent = enabled ? 'Disable' : 'Enable';
    toggle.addEventListener('click', function () {

      operations = operations.filter(function (op) {
        return !(op.family === 'addons' && op.rowKey === ROW.addon && op.targetId === addonId &&
          (op.kind === 'enable' || op.kind === 'disable'));
      });
      addItem({
        family: 'addons',
        kind: enabled ? 'disable' : 'enable',
        rowKey: ROW.addon,
        targetId: addonId
      });
      render();
    });

    if (queued !== 'remove') actions.appendChild(toggle);

    if (addon.managed) {
      var remove = document.createElement('button');
      remove.type = 'button';
      remove.className = 'danger';
      remove.textContent = 'Remove';
      remove.addEventListener('click', function () {
        addItem({ family: 'addons', kind: 'remove', rowKey: ROW.addon, targetId: addonId });
        render();
      });
      actions.appendChild(remove);
    }
    row.appendChild(actions);
    return row;
  }

  function queuedAddonLifecycle(addonId) {
    var found = null;
    operations.forEach(function (op) {
      if (op.family === 'addons' && op.rowKey === ROW.addon && op.targetId === addonId) found = op.kind;
    });
    return found;
  }

  function renderDiscover(panel) {
    var addons = snapshot.addons || [];

    var eligible = addons.filter(function (addon) { return (addon.catalogs || []).length >= 1; });
    var box = document.createElement('div');
    box.className = 'group';
    var heading = document.createElement('h3');
    heading.textContent = 'Discover catalogs';
    box.appendChild(heading);
    var hint = document.createElement('p');
    hint.className = 'help';
    hint.textContent = 'Choose an add-on to manage the catalogs it shows in Discover. Hiding a catalog ' +
      'here does not disable its add-on, its sources or its subtitles.';
    box.appendChild(hint);

    if (!eligible.length) {
      box.appendChild(emptyLine('No installed add-on exposes a catalog to Discover.'));
      panel.appendChild(box);
      return;
    }

    var selected = eligible.filter(function (addon) { return addon.addonId === discoverAddonScope; })[0] || eligible[0];
    discoverAddonScope = selected.addonId;
    var catalogs = (selected.catalogs || []).slice()
      .sort(function (a, b) { return a.position - b.position; });

    var selector = scopeSelect(
      'Add-on',
      eligible.map(function (addon) { return { id: addon.addonId, label: addon.name || addon.addonId }; }),
      discoverAddonScope,
      function (value) { discoverAddonScope = value; render(); }
    );
    var selectorLabel = selector.querySelector('.label');
    if (selectorLabel) {
      var count = document.createElement('span');
      count.className = 'sub';
      count.textContent = catalogs.length === 1 ? '1 catalog' : catalogs.length + ' catalogs';
      selectorLabel.appendChild(count);
    }
    box.appendChild(selector);

    var orderHint = document.createElement('p');
    orderHint.className = 'help';
    orderHint.textContent = 'Only one add-on\u2019s catalog order can be in a review at a time.';
    box.appendChild(orderHint);

    var scopeKey = 'addons|catalog|' + selected.addonId;
    var pendingOrder = pendingOrderIds('addons', ROW.catalogOrder);
    var pendingScope = pendingOrder ? scopeOfOrder(pendingOrder, ROW.catalogOrder) : null;
    if (pendingScope && pendingScope !== scopeKey) {
      var carried = eligible.filter(function (addon) {
        return 'addons|catalog|' + addon.addonId === pendingScope;
      })[0];
      var carriedNote = document.createElement('p');
      carriedNote.className = 'help';
      carriedNote.textContent = 'This review carries the catalog order for ' +
        (carried ? (carried.name || carried.addonId) : 'another add-on') + '. Ordering this add-on replaces it.';
      box.appendChild(carriedNote);
    }

    var items = catalogs.map(function (catalog) {
      return {
        id: catalogIdentity(selected.addonId, catalog),
        label: catalog.name || catalog.catalogId,
        catalog: catalog
      };
    });
    var byId = {};
    items.forEach(function (item) { byId[item.id] = item; });
    var ordered = completeOrder(items, scopeKey);
    var reorderable = ordered.length > 1;
    ordered.forEach(function (id, index) {
      var item = byId[id] || { id: id, label: id, catalog: { catalogType: '', catalogId: id, visibleInDiscover: true } };
      box.appendChild(catalogDiscoverRow(item, index, ordered, reorderable, scopeKey));
    });
    if (catalogs.length === 1) {
      box.appendChild(emptyLine('This add-on has one catalog, so there is nothing to reorder.'));
    }
    if (orderEditExcluded(scopeKey, 'addons', ROW.catalogOrder)) {
      box.appendChild(emptyLine('Not in this review: another add-on\u2019s catalog order is.'));
    }
    panel.appendChild(box);
  }

  function catalogDiscoverRow(item, index, ordered, reorderable, scopeKey) {
    var catalog = item.catalog || {};
    var line = document.createElement('div');
    line.className = 'row';
    var labelBox = document.createElement('div');
    labelBox.className = 'label';
    var title = document.createElement('span');
    title.className = 'title';
    title.textContent = (index + 1) + '. ' + item.label;
    labelBox.appendChild(title);

    var queued = queuedCatalogVisibility(item.id);
    var visible = queued ? queued === 'enable' : catalog.visibleInDiscover !== false;
    var sub = document.createElement('span');
    sub.className = 'sub';
    sub.textContent = 'Show in Discover';
    labelBox.appendChild(sub);
    if (queued) {
      var queuedNote = document.createElement('span');
      queuedNote.className = 'sub';
      queuedNote.textContent = 'Queued: ' + (visible ? 'shown' : 'hidden') +
        ' — applies after you confirm on the TV.';
      labelBox.appendChild(queuedNote);
    }
    line.appendChild(labelBox);

    var actions = document.createElement('div');
    actions.className = 'item-actions';
    if (reorderable) {
      var up = document.createElement('button');
      up.type = 'button';
      up.textContent = 'Up';
      up.disabled = index === 0;
      up.addEventListener('click', function () {
        move('addons', ROW.catalogOrder, ordered, index, -1, scopeKey);
      });
      var down = document.createElement('button');
      down.type = 'button';
      down.textContent = 'Down';
      down.disabled = index === ordered.length - 1;
      down.addEventListener('click', function () {
        move('addons', ROW.catalogOrder, ordered, index, 1, scopeKey);
      });
      actions.appendChild(up);
      actions.appendChild(down);
    }
    var toggle = document.createElement('button');
    toggle.type = 'button';
    toggle.textContent = visible ? 'Hide' : 'Show';
    toggle.addEventListener('click', function () {

      operations = operations.filter(function (op) {
        return !(op.family === 'addons' && op.rowKey === ROW.catalogDiscover && op.targetId === item.id);
      });
      addItem({
        family: 'addons',
        kind: visible ? 'disable' : 'enable',
        rowKey: ROW.catalogDiscover,
        targetId: item.id
      });
      render();
    });
    actions.appendChild(toggle);
    line.appendChild(actions);
    return line;
  }

  function queuedCatalogVisibility(id) {
    var found = null;
    operations.forEach(function (op) {
      if (op.family === 'addons' && op.rowKey === ROW.catalogDiscover && op.targetId === id) found = op.kind;
    });
    return found;
  }

  function catalogIdentity(addonId, catalog) {
    return [addonId, catalog.catalogType, catalog.catalogId].join('|');
  }

  function renderWidgetBuilder(panel) {
    var home = snapshot.home || { catalogs: [], widgets: [] };
    panel.appendChild(widgetAddGroup(home));
    widgetGroups(home).forEach(function (group) { panel.appendChild(group); });
  }

  function widgetGroups(home) {
    var widgets = (home.widgets || []).slice()
      .sort(function (a, b) { return a.position - b.position; });
    var pages = [];
    widgets.forEach(function (widget) {
      var id = widget.destinationId || 'home';
      var page = pages.filter(function (candidate) { return candidate.id === id; })[0];
      if (!page) {
        page = { id: id, label: widget.destinationLabel || id, widgets: [] };
        pages.push(page);
      }
      page.widgets.push(widget);
    });
    (home.widgetDestinations || []).forEach(function (destination) {
      if (pages.some(function (page) { return page.id === destination.id; })) return;
      pages.push({ id: destination.id, label: destination.label || destination.id, widgets: [] });
    });
    return pages.map(function (page) { return widgetGroup(home, page); });
  }

  function widgetGroup(home, page) {
    var box = document.createElement('div');
    box.className = 'group';
    var heading = document.createElement('h3');
    heading.textContent = 'Widgets on ' + page.label;
    box.appendChild(heading);
    if (!page.widgets.length) {
      box.appendChild(emptyLine('No widget on this page yet. Create one above.'));
      return box;
    }
    var scopeKey = 'widgets|' + page.id;
    var ordered = completeOrder(page.widgets.map(function (widget) {
      return { id: widget.widgetId, label: widget.label || widget.widgetId };
    }), scopeKey);

    var orderBlocked = pendingWidgetMembership() !== null;
    ordered.forEach(function (widgetId, index) {
      var widget = page.widgets.filter(function (candidate) {
        return candidate.widgetId === widgetId;
      })[0] || { widgetId: widgetId, label: widgetId };
      var row = document.createElement('div');
      row.className = 'row';
      var labelBox = document.createElement('div');
      labelBox.className = 'label';
      var title = document.createElement('span');
      title.className = 'title';
      title.textContent = (index + 1) + '. ' + (widget.label || widget.widgetId);
      labelBox.appendChild(title);
      if (widget.detail) {
        var detail = document.createElement('span');
        detail.className = 'sub';
        detail.textContent = widget.detail;
        labelBox.appendChild(detail);
      }

      if (widget.available === false) {
        var unavailable = document.createElement('span');
        unavailable.className = 'sub';
        unavailable.textContent = 'Not on the page right now — its source is unavailable';
        labelBox.appendChild(unavailable);
      }
      row.appendChild(labelBox);
      var actions = document.createElement('div');
      actions.className = 'item-actions';
      var up = document.createElement('button');
      up.type = 'button';
      up.textContent = 'Move up';
      up.disabled = orderBlocked || index === 0;
      up.addEventListener('click', function () { moveWidget(page, ordered, index, -1); });
      var down = document.createElement('button');
      down.type = 'button';
      down.textContent = 'Move down';
      down.disabled = orderBlocked || index === ordered.length - 1;
      down.addEventListener('click', function () { moveWidget(page, ordered, index, 1); });
      var remove = document.createElement('button');
      remove.type = 'button';
      remove.className = 'danger';
      remove.textContent = 'Delete';
      remove.addEventListener('click', function () {

        addItem({ family: 'home', kind: 'remove', rowKey: ROW.widget, targetId: widget.widgetId });

        render();
      });
      actions.appendChild(up);
      actions.appendChild(down);
      actions.appendChild(remove);
      row.appendChild(actions);
      box.appendChild(row);
    });
    var note = document.createElement('p');
    note.className = 'help';
    note.textContent = 'A move or a deletion is applied only after you confirm on the TV.';
    box.appendChild(note);
    if (orderBlocked) {
      var blocked = document.createElement('p');
      blocked.className = 'help';
      blocked.textContent = WIDGET_MEMBERSHIP_BLOCKS_ORDER;
      box.appendChild(blocked);
    }
    return box;
  }

  function moveWidget(page, ids, index, delta) {
    var target = index + delta;
    if (target < 0 || target >= ids.length) return;

    if (pendingWidgetMembership()) return;
    var next = ids.slice();
    var moved = next.splice(index, 1)[0];
    next.splice(target, 0, moved);
    orderEdits['widgets|' + page.id] = next;

    addItem({
      family: 'home',
      kind: 'reorder',
      rowKey: ROW.widgetOrder,
      value: { kind: 'order', ids: widgetOrderAcrossDestinations(page.id, next) }
    }, true);
    render();
  }

  function pendingWidgetMembership() {
    var found = null;
    operations.forEach(function (op) {
      if (op.family !== 'home' || op.rowKey !== ROW.widget) return;
      if (op.kind === 'add' || op.kind === 'remove') found = op;
    });
    return found;
  }

  function pendingWidgetOrder() {
    var found = null;
    operations.forEach(function (op) {
      if (op.family === 'home' && op.kind === 'reorder' && op.rowKey === ROW.widgetOrder) found = op;
    });
    return found;
  }

  var WIDGET_MEMBERSHIP_BLOCKS_ORDER =
    'This review already adds or deletes a widget, so its rows cannot be reordered in the ' +
    'same review — confirm that change on the TV first.';
  var WIDGET_ORDER_PLACES_NEW_ROW =
    'This review already carries a widget order: a widget added here is placed after the ' +
    'rows you reordered.';

  function widgetOrderAcrossDestinations(destinationId, localIds) {
    var all = ((snapshot.home && snapshot.home.widgets) || []).slice()
      .sort(function (a, b) { return a.position - b.position; });
    var members = all
      .filter(function (widget) { return (widget.destinationId || 'home') === destinationId; })
      .map(function (widget) { return widget.widgetId; });
    var next = [];
    var cursor = 0;
    all.forEach(function (widget) {
      if (members.indexOf(widget.widgetId) < 0) {
        next.push(widget.widgetId);
        return;
      }
      next.push(localIds[cursor]);
      cursor += 1;
    });
    return next;
  }

  var COLLECTION_ARM_MARKER = 'page';

  function widgetSourceText(destinationId, kind, itemId) {
    var parts = String(itemId).split('|');
    if (kind === 'addon') {
      return [destinationId, 'addon', parts[0], parts[1], parts[2]].join('|');
    }
    return [destinationId, 'collection', parts[0], parts[1], COLLECTION_ARM_MARKER].join('|');
  }

  function pendingWidgetAdds() {
    return operations.filter(function (op) {
      return op.family === 'home' && op.kind === 'add' && op.rowKey === ROW.widget;
    });
  }

  function isWidgetAddQueued(sourceText) {
    return pendingWidgetAdds().some(function (op) { return op.targetId === sourceText; });
  }

  function widgetAddQueuedLabel(home, sourceText) {
    var parts = String(sourceText || '').split('|');
    var source;
    if (parts[1] === 'collection') {
      var group = (home.widgetCollectionGroups || []).filter(function (candidate) {
        return candidate.packId === parts[2] && candidate.groupKey === parts[3];
      })[0];
      source = group && group.name ? group.name : parts[2] + ' · ' + parts[3];
    } else {
      var catalog = (home.widgetCatalogs || []).filter(function (candidate) {
        return candidate.addonId === parts[2] &&
          candidate.catalogType === parts[3] &&
          candidate.catalogId === parts[4];
      })[0];
      source = catalog && catalog.name ? catalog.name : parts[2] + ' · ' + parts[4];
    }
    var destination = (home.widgetDestinations || []).filter(function (candidate) {
      return candidate.id === parts[0];
    })[0];
    return {
      source: source,
      destination: (destination && (destination.label || destination.id)) || parts[0]
    };
  }

  function queueWidgetAdd(sourceText) {
    var replaced = isWidgetAddQueued(sourceText);
    addItem({
      family: 'home',
      kind: 'add',
      rowKey: ROW.widget,
      targetId: sourceText,
      value: { kind: 'text', text: sourceText }
    });
    return replaced;
  }

  function discardWidgetAdd(sourceText) {
    operations = operations.filter(function (op) {
      return !(op.family === 'home' && op.kind === 'add' && op.rowKey === ROW.widget &&
        op.targetId === sourceText);
    });
    widgetAddReplaced = null;
    updateReview();
    render();
  }

  function widgetAddGroup(home) {
    var destinations = home.widgetDestinations || [];
    var catalogs = home.widgetCatalogs || [];
    var groups = home.widgetCollectionGroups || [];

    var box = document.createElement('div');
    box.className = 'group';
    var heading = document.createElement('h3');
    heading.textContent = 'Add a widget';
    box.appendChild(heading);

    if (!destinations.length) {
      box.appendChild(emptyLine('This TV offers no destination for a created widget.'));
      return box;
    }
    var kinds = [];
    if (catalogs.length) kinds.push({ id: 'addon', label: 'Add-on catalog' });
    if (groups.length) kinds.push({ id: 'collection', label: 'Collection page' });
    if (!kinds.length) {
      box.appendChild(emptyLine('No catalog or collection page is available to add.'));
      return box;
    }

    var destination = destinations.filter(function (d) { return d.id === widgetAddDestination; })[0] || destinations[0];
    widgetAddDestination = destination.id;
    var kind = kinds.filter(function (k) { return k.id === widgetAddKind; })[0] || kinds[0];
    widgetAddKind = kind.id;

    var sources = (kind.id === 'addon')
      ? catalogs.map(function (c) {
        return { id: [c.addonId, c.catalogType, c.catalogId].join('|'), label: c.name || c.catalogId };
      })
      : groups.map(function (g) {
        return { id: [g.packId, g.groupKey].join('|'), label: g.name || g.groupKey };
      });
    var source = sources.filter(function (s) { return s.id === widgetAddItem; })[0] || sources[0];
    widgetAddItem = source.id;

    box.appendChild(scopeSelect(
      'Destination',
      destinations.map(function (d) { return { id: d.id, label: d.label || d.id }; }),
      destination.id,
      function (value) { widgetAddDestination = value; render(); }
    ));
    if (kinds.length > 1) {
      box.appendChild(scopeSelect(
        'Content source',
        kinds,
        kind.id,
        function (value) { widgetAddKind = value; widgetAddItem = null; render(); }
      ));
    }
    box.appendChild(scopeSelect(
      kind.id === 'addon' ? 'Catalog' : 'Collection page',
      sources,
      source.id,
      function (value) { widgetAddItem = value; render(); }
    ));

    var sourceText = widgetSourceText(destination.id, kind.id, source.id);

    var add = document.createElement('button');
    add.type = 'button';
    add.textContent = 'Add widget';
    add.addEventListener('click', function () {
      widgetAddReplaced = queueWidgetAdd(sourceText) ? sourceText : null;
      render();
    });
    box.appendChild(add);

    pendingWidgetAdds().forEach(function (queued) {
      var queuedLabel = widgetAddQueuedLabel(home, queued.targetId);
      var line = document.createElement('div');
      line.className = 'row';
      var labelBox = document.createElement('div');
      labelBox.className = 'label';
      var title = document.createElement('span');
      title.className = 'title';
      title.textContent = 'Queued: add ' + queuedLabel.source + ' on ' + queuedLabel.destination;
      labelBox.appendChild(title);
      line.appendChild(labelBox);
      var actions = document.createElement('div');
      actions.className = 'item-actions';
      var discard = document.createElement('button');
      discard.type = 'button';
      discard.textContent = 'Discard';
      discard.setAttribute('aria-label', 'Discard the queued creation of ' + queuedLabel.source);
      discard.addEventListener('click', function () { discardWidgetAdd(queued.targetId); });
      actions.appendChild(discard);
      line.appendChild(actions);
      box.appendChild(line);
    });

    if (widgetAddReplaced !== null && isWidgetAddQueued(widgetAddReplaced)) {
      var replacedNote = document.createElement('p');
      replacedNote.className = 'help';
      replacedNote.textContent = 'Already queued — adding ' +
        widgetAddQueuedLabel(home, widgetAddReplaced).source +
        ' again replaced that queued creation instead of queueing a second one.';
      box.appendChild(replacedNote);
    }

    var note = document.createElement('p');
    note.className = 'help';
    note.textContent = 'Each queued widget is created only after you confirm on the TV.';
    box.appendChild(note);

    if (pendingWidgetOrder()) {
      var placed = document.createElement('p');
      placed.className = 'help';
      placed.textContent = WIDGET_ORDER_PLACES_NEW_ROW;
      box.appendChild(placed);
    }
    return box;
  }

  function renderCollections(panel) {
    var collections = snapshot.collections || { packs: [], pages: [] };

    var packs = document.createElement('div');
    packs.className = 'group';
    var packsHeading = document.createElement('h3');
    packsHeading.textContent = 'Collection packs';
    packs.appendChild(packsHeading);
    if (!(collections.packs || []).length) packs.appendChild(emptyLine('No collection packs.'));
    (collections.packs || []).forEach(function (pack) {
      var row = document.createElement('div');
      row.className = 'row';
      var labelBox = document.createElement('div');
      labelBox.className = 'label';
      var title = document.createElement('span');
      title.className = 'title';
      title.textContent = pack.name || pack.packId;
      labelBox.appendChild(title);
      var sub = document.createElement('span');
      sub.className = 'sub';
      sub.textContent = (pack.origin || 'link hidden') + ' · ' + pack.groupCount +
        ' groups, ' + pack.tileCount + ' rows';
      labelBox.appendChild(sub);
      row.appendChild(labelBox);
      var actions = document.createElement('div');
      actions.className = 'item-actions';
      var remove = document.createElement('button');
      remove.type = 'button';
      remove.className = 'danger';
      remove.textContent = 'Remove';
      remove.addEventListener('click', function () {
        addItem({ family: 'collections', kind: 'remove', rowKey: ROW.pack, targetId: pack.packId });
      });
      actions.appendChild(remove);
      row.appendChild(actions);
      packs.appendChild(row);
    });
    panel.appendChild(packs);

    var importBox = document.createElement('div');
    importBox.className = 'group';
    var importHeading = document.createElement('h3');
    importHeading.textContent = 'Import a collection pack';
    importBox.appendChild(importHeading);
    var form = document.createElement('div');
    form.className = 'add-form';
    var url = document.createElement('input');
    url.type = 'url';
    url.placeholder = 'https://host/pack.json';
    url.setAttribute('aria-label', 'Collection pack URL');
    var submit = document.createElement('button');
    submit.type = 'button';
    submit.textContent = 'Import';
    submit.addEventListener('click', function () {
      var value = url.value.trim();
      if (!value) return;
      addItem({
        family: 'collections',
        kind: 'import',
        rowKey: ROW.pack,
        value: { kind: 'text', text: value }
      });
      url.value = '';
    });
    form.appendChild(url);
    form.appendChild(submit);
    importBox.appendChild(form);
    var note = document.createElement('p');
    note.className = 'help';
    note.textContent = 'The pack is downloaded only after you confirm on the TV.';
    importBox.appendChild(note);
    panel.appendChild(importBox);

    panel.appendChild(collectionPageEditor(collections));
  }

  function collectionPageEditor(collections) {
    var pages = collections.pages || [];
    var box = document.createElement('div');
    box.className = 'group';
    var heading = document.createElement('h3');
    heading.textContent = 'Collection pages';
    box.appendChild(heading);
    var hint = document.createElement('p');
    hint.className = 'help';
    hint.textContent = 'Every imported page is listed, including pages with a single row. ' +
      'Choose a page to manage its rows and their order.';
    box.appendChild(hint);

    if (collections.pagesTruncated) {
      box.appendChild(emptyLine(
        'Only the first ' + pages.length + ' pages are listed here — this profile imports more than that.'
      ));
    }
    if (!pages.length) {
      box.appendChild(emptyLine('No imported page to manage.'));
      return box;
    }

    var pageId = function (page) { return [page.packId, page.groupKey, page.tileKey].join('|'); };
    var labelOf = function (page) {
      return page.label || ((page.groupName ? page.groupName + ' \u00b7 ' : '') + (page.title || page.tileKey));
    };
    var selected = pages.filter(function (page) { return pageId(page) === collectionPageScope; })[0] || pages[0];
    collectionPageScope = pageId(selected);
    var rows = (selected.rows || []).slice().sort(function (a, b) { return a.position - b.position; });

    var selector = scopeSelect(
      'Page',
      pages.map(function (page) { return { id: pageId(page), label: labelOf(page) }; }),
      collectionPageScope,
      function (value) { collectionPageScope = value; render(); }
    );
    var selectorLabel = selector.querySelector('.label');
    if (selectorLabel) {
      var count = document.createElement('span');
      count.className = 'sub';
      count.textContent = rows.length === 1 ? '1 row' : rows.length + ' rows';
      selectorLabel.appendChild(count);
    }
    box.appendChild(selector);

    var orderHint = document.createElement('p');
    orderHint.className = 'help';
    orderHint.textContent = 'Only one page\u2019s row order can be in a review at a time.';
    box.appendChild(orderHint);

    var scopeKey = 'collections|page|' + collectionPageScope;
    var pendingOrder = pendingOrderIds('collections', ROW.collectionRowOrder);
    var pendingScope = pendingOrder ? scopeOfOrder(pendingOrder, ROW.collectionRowOrder) : null;
    if (pendingScope && pendingScope !== scopeKey) {
      var carried = pages.filter(function (page) {
        return 'collections|page|' + pageId(page) === pendingScope;
      })[0];
      var carriedNote = document.createElement('p');
      carriedNote.className = 'help';
      carriedNote.textContent = 'This review carries the row order for ' +
        (carried ? labelOf(carried) : 'another page') + '. Ordering this page replaces it.';
      box.appendChild(carriedNote);
    }

    var items = rows.map(function (row) {
      return {
        id: [selected.packId, selected.groupKey, selected.tileKey, row.rowKey].join('|'),
        label: row.title || row.rowKey,
        rowKey: row.rowKey,
        enabled: row.enabled
      };
    });
    var byId = {};
    items.forEach(function (item) { byId[item.id] = item; });
    var ordered = completeOrder(items, scopeKey);
    var reorderable = ordered.length > 1;
    ordered.forEach(function (id, index) {
      var item = byId[id] || { id: id, label: id, enabled: true };
      box.appendChild(collectionRowEditor(item, index, ordered, reorderable, scopeKey));
    });
    if (rows.length === 1) {
      box.appendChild(emptyLine('A single-row page has no row order to change.'));
    }
    if (selected.truncated) {
      box.appendChild(emptyLine('More rows exist than are shown here.'));
    }
    if (orderEditExcluded(scopeKey, 'collections', ROW.collectionRowOrder)) {
      box.appendChild(emptyLine('Not in this review: another page\u2019s row order is.'));
    }
    return box;
  }

  function collectionRowEditor(item, index, ordered, reorderable, scopeKey) {
    var line = document.createElement('div');
    line.className = 'row';
    var labelBox = document.createElement('div');
    labelBox.className = 'label';
    var title = document.createElement('span');
    title.className = 'title';
    title.textContent = (index + 1) + '. ' + item.label;
    labelBox.appendChild(title);

    var queued = queuedRowVisibility(item.id);
    var enabled = queued ? queued === 'enable' : item.enabled !== false;
    if (queued) {
      var queuedNote = document.createElement('span');
      queuedNote.className = 'sub';
      queuedNote.textContent = 'Queued: ' + (enabled ? 'shown' : 'hidden') +
        ' — applies after you confirm on the TV.';
      labelBox.appendChild(queuedNote);
    }
    line.appendChild(labelBox);

    var actions = document.createElement('div');
    actions.className = 'item-actions';
    if (reorderable) {
      var up = document.createElement('button');
      up.type = 'button';
      up.textContent = 'Up';
      up.disabled = index === 0;
      up.addEventListener('click', function () {
        move('collections', ROW.collectionRowOrder, ordered, index, -1, scopeKey);
      });
      var down = document.createElement('button');
      down.type = 'button';
      down.textContent = 'Down';
      down.disabled = index === ordered.length - 1;
      down.addEventListener('click', function () {
        move('collections', ROW.collectionRowOrder, ordered, index, 1, scopeKey);
      });
      actions.appendChild(up);
      actions.appendChild(down);
    }
    var toggle = document.createElement('button');
    toggle.type = 'button';
    toggle.textContent = enabled ? 'Hide' : 'Show';
    toggle.addEventListener('click', function () {

      operations = operations.filter(function (op) {
        return !(op.family === 'collections' && op.rowKey === ROW.collectionRow && op.targetId === item.id);
      });
      addItem({
        family: 'collections',
        kind: enabled ? 'disable' : 'enable',
        rowKey: ROW.collectionRow,
        targetId: item.id
      });
      render();
    });
    actions.appendChild(toggle);
    line.appendChild(actions);
    return line;
  }

  function queuedRowVisibility(id) {
    var found = null;
    operations.forEach(function (op) {
      if (op.family === 'collections' && op.rowKey === ROW.collectionRow && op.targetId === id) {
        found = op.kind;
      }
    });
    return found;
  }

  function completeOrder(items, scopeKey) {
    var ids = items.map(function (i) { return i.id; });
    var edited = (orderEdits[scopeKey] || []).filter(function (id) { return ids.indexOf(id) >= 0; });
    return edited.concat(ids.filter(function (id) { return edited.indexOf(id) < 0; }));
  }

  function move(family, rowKey, ids, index, delta, scopeKey) {
    var target = index + delta;
    if (target < 0 || target >= ids.length) return;
    var next = ids.slice();
    var moved = next.splice(index, 1)[0];
    next.splice(target, 0, moved);
    orderEdits[scopeKey] = next;

    addItem({ family: family, kind: 'reorder', rowKey: rowKey, value: { kind: 'order', ids: next } }, true);
    render();
  }

  function pendingOrderIds(family, rowKey) {
    var found = null;
    operations.forEach(function (op) {
      if (op.family === family && op.kind === 'reorder' && op.rowKey === rowKey) found = op;
    });
    return found && found.value && found.value.kind === 'order' ? found.value.ids : null;
  }

  function scopeOfOrder(ids, rowKey) {
    var first = ids && ids.length ? String(ids[0]) : '';
    if (rowKey === ROW.catalogOrder) return 'addons|catalog|' + first.split('|')[0];
    if (rowKey === ROW.collectionRowOrder) return 'collections|page|' + first.split('|').slice(0, 3).join('|');
    return null;
  }

  function orderEditExcluded(scopeKey, family, rowKey) {
    if (!orderEdits[scopeKey]) return false;
    var pending = pendingOrderIds(family, rowKey);
    if (!pending) return true;
    var scope = scopeOfOrder(pending, rowKey);
    if (scope === null) return false;
    return scope !== scopeKey;
  }

  function scopeSelect(labelText, options, selectedId, onChange) {
    var row = document.createElement('div');
    row.className = 'row';
    var labelBox = document.createElement('div');
    labelBox.className = 'label';
    var title = document.createElement('span');
    title.className = 'title';
    title.textContent = labelText;
    labelBox.appendChild(title);
    row.appendChild(labelBox);
    var control = document.createElement('div');
    control.className = 'control wide';
    var select = document.createElement('select');
    select.setAttribute('aria-label', labelText);
    options.forEach(function (option) {
      var node = document.createElement('option');
      node.value = option.id;
      node.textContent = option.label;
      if (option.id === selectedId) node.selected = true;
      select.appendChild(node);
    });
    select.addEventListener('change', function () { onChange(select.value); });
    control.appendChild(select);
    row.appendChild(control);
    return row;
  }

  function addItem(operation, replaceOrder) {
    var key = operation.family + '|' + operation.kind + '|' + operation.rowKey + '|' +
      (operation.targetId || '');
    operations = operations.filter(function (op) {
      var opKey = op.family + '|' + op.kind + '|' + op.rowKey + '|' + (op.targetId || '');
      if (opKey === key) return false;

      if (replaceOrder && op.family === operation.family && op.kind === 'reorder' &&
          op.rowKey === operation.rowKey) return false;
      return true;
    });
    operations.push(operation);
    updateReview();
  }

  function emptyLine(text) {
    var p = document.createElement('p');
    p.className = 'empty';
    p.textContent = text;
    return p;
  }

  function updateReview() {
    if (!el.review) return;
    el.review.disabled = operations.length === 0 || !!draftId;
    el.dirty.textContent = operations.length === 0
      ? 'No changes yet'
      : (operations.length === 1 ? '1 change' : operations.length + ' changes');
  }

  function submitDraft() {
    if (!operations.length) return;
    setError('');
    setBanner('');
    el.review.disabled = true;
    el.review.textContent = 'Sending…';
    api('POST', '/api/draft', { operations: operations }).then(function (created) {
      if (created.status !== 200 || !created.body) {
        el.review.textContent = 'Review changes';
        if (created.status === 409) {
          setError('The TV is already waiting on a confirmation. Finish it on the TV first.');
          return;
        }
        if (created.status === 400) {
          setError('The TV refused a change: ' + describeField(created.body) + '.');
          return;
        }
        handleFailure(created, 'The TV did not accept these changes.');
        return;
      }
      draftId = created.body.draftId;
      api('POST', '/api/draft/' + encodeURIComponent(draftId) + '/submit', {}).then(function (sent) {
        el.review.textContent = 'Review changes';
        if (sent.status === 409) {
          setError('The TV’s settings changed while you were editing. Reload and review again.');
          draftId = null;
          updateReview();
          return;
        }
        if (sent.status !== 200) {
          draftId = null;
          updateReview();
          handleFailure(sent, 'The TV did not take this submission.');
          return;
        }
        showResult({ state: 'pending_confirmation', operations: [] });
        startPolling();
      }).catch(function () {
        el.review.textContent = 'Review changes';
        draftId = null;
        updateReview();
        setError('Lost the connection to the TV.');
      });
    }).catch(function () {
      el.review.textContent = 'Review changes';
      updateReview();
      setError('Lost the connection to the TV.');
    });
  }

  function describeField(body) {
    if (!body) return 'unknown reason';
    var field = body.field ? String(body.field) : '';
    var reason = body.reason ? String(body.reason) : 'rejected';
    return field ? field + ': ' + reason : reason;
  }

  var LIVE_STATES = {
    editing: true,
    submitted: true,
    applying: true
  };

  function isLiveState(state) { return LIVE_STATES[state] === true; }

  function isWaitingView(state) {
    return state === 'pending_confirmation' || isLiveState(state);
  }

  function startPolling() {
    stopPolling();
    pollActive = true;
    pollDelay = 400;
    schedulePoll();
  }

  function schedulePoll() {
    if (!pollActive || !draftId) return;
    if (document.visibilityState === 'hidden') return;
    pollTimer = window.setTimeout(pollOnce, pollDelay);
  }

  function pollOnce() {
    if (!pollActive || !draftId) return;
    api('GET', '/api/draft/' + encodeURIComponent(draftId)).then(function (result) {
      if (!pollActive) return;
      if (result.status !== 200 || !result.body) {
        if (result.status === 401 || result.status === 410) {
          sessionLost(result.status);
          return;
        }
        pollDelay = Math.min(Math.round(pollDelay * 1.5), 1000);
        schedulePoll();
        return;
      }
      var state = result.body.status;
      if (isLiveState(state)) {
        pollDelay = Math.min(Math.round(pollDelay * 1.5), 1000);
        schedulePoll();
        return;
      }
      stopPolling();
      showResult(result.body);
    }).catch(function () {
      if (!pollActive) return;
      pollDelay = Math.min(Math.round(pollDelay * 1.5), 1000);
      schedulePoll();
    });
  }

  function stopPolling() {
    pollActive = false;
    if (pollTimer) {
      window.clearTimeout(pollTimer);
      pollTimer = null;
    }
  }

  var STATE_TITLES = {
    pending_confirmation: 'Waiting for your TV',
    editing: 'Not sent yet',
    submitted: 'Waiting for your TV',
    applying: 'Applying on the TV',
    applied: 'Applied on the TV',
    partially_applied: 'Some changes were applied',
    failed: 'Finished with problems',
    stale: 'The TV changed first',
    rejected: 'Cancelled on the TV',
    expired: 'Session expired',
    session_ended: 'Session ended',
    ended: 'Session ended'
  };

  var STATE_NOTES = {
    pending_confirmation: 'Review the summary on your TV and confirm there. Nothing has changed yet.',
    editing: 'This draft has not been sent to the TV yet. Review your changes and send them again.',
    submitted: 'Your changes are on the TV, waiting to be reviewed there. Nothing has changed yet.',
    applying: 'The TV is applying your changes now. This page updates by itself when it finishes.',
    applied: 'Every change was applied.',
    partially_applied: 'Only the changes marked Applied were written. The rest were not applied, ' +
      'and nothing that was written was rolled back.',
    failed: 'Some changes were not applied. The list below is exactly what happened.',
    stale: 'The TV’s settings changed before your changes reached it, so nothing was applied.',
    rejected: 'Nothing was changed.',
    expired: 'Start a new session on the TV.',
    session_ended: 'Start a new session on the TV.',
    ended: 'Start a new session on the TV.'
  };

  function showResult(body) {
    show(el.app, false);
    show(el.result, true);
    var state = body && body.status ? String(body.status) : 'pending_confirmation';
    el.resultTitle.textContent = STATE_TITLES[state] || 'Result';
    el.resultNote.textContent = STATE_NOTES[state] || '';

    el.resultList.textContent = '';
    var list = (body && body.operations) || [];
    list.forEach(function (operation) {
      var item = document.createElement('li');
      var badge = document.createElement('span');
      badge.className = 'state ' + (operation.outcome || 'pending');
      badge.textContent = labelForOutcome(operation.outcome);
      item.appendChild(badge);
      var text = document.createElement('span');
      text.textContent = operation.family + ' · ' + (operation.rowKey || '');
      if (operation.reason) {
        var why = document.createElement('span');
        why.className = 'why';
        why.textContent = operation.reason;
        text.appendChild(why);
      }
      item.appendChild(text);
      el.resultList.appendChild(item);
    });

    var again = !isWaitingView(state);
    show(el.resultAgain, again);
    if (!again) startPolling();
  }

  function labelForOutcome(outcome) {
    if (outcome === 'applied') return 'Applied';
    if (outcome === 'failed') return 'Failed';
    if (outcome === 'not_attempted') return 'Not applied';
    return 'Pending';
  }

  function startCountdown() {
    stopCountdown();
    countdownTimer = window.setInterval(tickCountdown, 1000);
  }

  function tickCountdown() {
    if (ended) return;
    remainingMs -= 1000;
    if (remainingMs <= 0) {
      remainingMs = 0;
      el.remaining.textContent = 'Expired';
      stopCountdown();
      sessionLost(410);
      return;
    }
    var seconds = Math.floor(remainingMs / 1000);
    var minutes = Math.floor(seconds / 60);
    el.remaining.textContent = minutes + ':' + String(seconds % 60).padStart(2, '0') + ' left';
  }

  function stopCountdown() {
    if (countdownTimer) {
      window.clearInterval(countdownTimer);
      countdownTimer = null;
    }
  }

  function readFragmentToken() {
    var hash = window.location.hash || '';
    if (!hash) return null;
    var raw = hash.charAt(0) === '#' ? hash.slice(1) : hash;
    if (!raw) return null;
    var cleaned = normalizeCode(raw);
    try {
      window.history.replaceState(null, document.title, window.location.pathname);
    } catch (e) {

    }
    return cleaned.length === 32 ? cleaned : null;
  }

  function bind() {
    el = {
      gate: $('gate'),
      gateForm: $('gate-form'),
      gateSubmit: $('gate-submit'),
      gateError: $('gate-error'),
      code: $('code'),
      app: $('app'),
      appError: $('app-error'),
      banner: $('banner'),
      tabs: $('tabs'),
      panels: $('panels'),
      review: $('review'),
      dirty: $('dirty'),
      end: $('end'),
      remaining: $('remaining'),
      result: $('result'),
      resultTitle: $('result-title'),
      resultNote: $('result-note'),
      resultList: $('result-list'),
      resultAgain: $('result-again')
    };

    el.gateForm.addEventListener('submit', function (event) {
      event.preventDefault();
      tryManualCode(el.code.value);
    });

    el.review.addEventListener('click', submitDraft);

    el.end.addEventListener('click', function () {
      stopPolling();
      stopCountdown();
      ended = true;
      show(el.app, false);
      show(el.result, false);
      show(el.gate, false);
      document.body.textContent = '';
      var done = document.createElement('section');
      var heading = document.createElement('h1');
      heading.textContent = 'You can close this page.';
      done.appendChild(heading);
      var line = document.createElement('p');
      line.className = 'lede';
      line.textContent = 'Press Stop on the TV when you are finished.';
      done.appendChild(line);
      document.body.appendChild(done);
    });

    el.resultAgain.addEventListener('click', function () {
      draftId = null;
      operations = [];
      orderEdits = {};
      show(el.result, false);
      show(el.app, true);
      updateReview();
      loadState();
    });

    document.addEventListener('visibilitychange', function () {
      if (document.visibilityState === 'hidden') {
        if (pollTimer) {
          window.clearTimeout(pollTimer);
          pollTimer = null;
        }
        return;
      }
      if (pollActive) {
        pollDelay = 400;
        schedulePoll();
      }
    });

    window.addEventListener('pagehide', function () {
      stopPolling();
      stopCountdown();
    });
  }

  function probeSession() {
    return api('GET', '/api/session').then(function (result) {
      if (result.status !== 200 || !result.body) {
        if (result.status === 401 || result.status === 410) {
          sessionLost(result.status);
          return;
        }
        setError('The TV did not answer. Start a new session on the TV.');
        show(el.app, false);
        return;
      }
      remainingMs = Number(result.body.remainingMs) || 0;
      el.remaining.textContent = Math.max(1, Math.floor(remainingMs / 1000 / 60)) + ' min left';
      startCountdown();
    }).catch(function () {
      setError('Could not reach the TV. Check that it is on the same network.');
    });
  }

  function boot() {
    bind();
    token = readFragmentToken();
    if (token) {
      show(el.gate, false);
      show(el.app, true);
      probeSession();
      loadState();
      return;
    }

    show(el.app, false);
    show(el.gate, true);
    el.code.focus();
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();
