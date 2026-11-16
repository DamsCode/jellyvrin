// Adjustments to the Jellyfin web page so it works inside a VR panel.
//
// 1. Drop-down lists. The native list of a <select> is a separate Android window, and
//    inside a VR panel the system refuses to open it ("Window type mismatch") and kills
//    the app. Jellyfin uses <select> for subtitles, audio tracks and versions, so tapping
//    any of them crashed. The tap is caught before the browser sees it and a plain HTML
//    menu is shown instead; picking an entry sets the <select> and fires the same events
//    a real choice would.
// 2. Keyboard. A search box that keeps the cursor after the search is done brings the
//    keyboard back on every tap, over the results being pointed at. The box is left as
//    soon as something else is tapped or Enter is pressed.
(function () {
  if (window.__jqSelectMenu) return;
  window.__jqSelectMenu = true;

  var MENU_ID = 'jq-select-menu';
  var openedAt = 0;

  function closeMenu() {
    var old = document.getElementById(MENU_ID);
    if (old) old.remove();
  }

  function selectOf(target) {
    if (!target || !target.closest) return null;
    var select = target.closest('select');
    if (!select || select.disabled || select.multiple || select.size > 1) return null;
    if (select.closest('#' + MENU_ID)) return null;
    return select;
  }

  function choose(select, index) {
    if (select.selectedIndex === index) return;
    select.selectedIndex = index;
    select.dispatchEvent(new Event('input', { bubbles: true }));
    select.dispatchEvent(new Event('change', { bubbles: true }));
  }

  function openMenu(select) {
    closeMenu();
    var scrim = document.createElement('div');
    scrim.id = MENU_ID;
    scrim.style.cssText = 'position:fixed;left:0;top:0;right:0;bottom:0;z-index:2147483647;' +
      'background:rgba(0,0,0,.6);display:flex;align-items:center;justify-content:center;';
    var box = document.createElement('div');
    box.style.cssText = 'min-width:420px;max-width:80vw;max-height:80vh;overflow-y:auto;' +
      'background:#1c1c24;border:1px solid #3a3a48;border-radius:14px;padding:8px 0;' +
      'box-shadow:0 12px 48px rgba(0,0,0,.7);font-family:inherit;';

    function addRow(text, selected, disabled, onPick) {
      var row = document.createElement('div');
      row.textContent = (selected ? '✓  ' : '  ') + text;
      var base = 'padding:16px 28px;font-size:24px;white-space:nowrap;' +
        'color:' + (disabled ? '#777' : '#f4f4f8') + ';';
      var bg = selected ? 'background:#3a2f5a;' : '';
      row.style.cssText = base + bg + (disabled ? '' : 'cursor:pointer;');
      if (!disabled) {
        row.addEventListener('mouseenter', function () { row.style.background = '#4a4a62'; });
        row.addEventListener('mouseleave', function () { row.style.background = selected ? '#3a2f5a' : ''; });
        row.addEventListener('click', function (e) {
          e.preventDefault();
          e.stopPropagation();
          onPick();
          closeMenu();
        });
      }
      box.appendChild(row);
      return row;
    }

    var selectedRow = null;
    function addOption(opt) {
      if (opt.hidden) return;
      var row = addRow(opt.text || opt.label || opt.value, opt.selected, opt.disabled,
        function () { choose(select, opt.index); });
      if (opt.selected) selectedRow = row;
    }

    Array.prototype.forEach.call(select.children, function (child) {
      if (child.tagName === 'OPTION') {
        addOption(child);
      } else if (child.tagName === 'OPTGROUP') {
        var heading = document.createElement('div');
        heading.textContent = child.label;
        heading.style.cssText = 'padding:12px 28px 4px;font-size:18px;color:#9a9ab0;';
        box.appendChild(heading);
        Array.prototype.forEach.call(child.children, addOption);
      }
    });

    scrim.addEventListener('click', function (e) {
      if (e.target === scrim && Date.now() - openedAt > 300) closeMenu();
    });
    scrim.appendChild(box);
    // Inside a modal <dialog> the rest of the page cannot be reached, so the menu goes in it
    (select.closest('dialog') || document.body).appendChild(scrim);
    if (selectedRow) selectedRow.scrollIntoView({ block: 'center' });
  }

  // Catch the press before the browser decides to open its own list, and open ours on the click.
  function intercept(event) {
    var select = selectOf(event.target);
    if (!select) return;
    event.preventDefault();
    event.stopImmediatePropagation();
    if (event.type === 'click') {
      openedAt = Date.now();
      openMenu(select);
    }
  }
  ['pointerdown', 'mousedown', 'mouseup', 'click'].forEach(function (type) {
    window.addEventListener(type, intercept, true);
  });

  window.addEventListener('keydown', function (event) {
    if (event.key === 'Escape' && document.getElementById(MENU_ID)) {
      event.preventDefault();
      closeMenu();
      return;
    }
    if (event.key === 'Enter' || event.key === ' ') {
      var select = selectOf(event.target);
      if (select) {
        event.preventDefault();
        event.stopImmediatePropagation();
        openedAt = Date.now();
        openMenu(select);
      }
    }
  }, true);

  // Leaving a text box closes the keyboard
  function isTextField(el) {
    return el && el.closest && el.closest('input:not([type=button]):not([type=checkbox]):not([type=radio]):not([type=submit]), textarea, [contenteditable=""], [contenteditable="true"], label');
  }
  function leaveTextField() {
    var active = document.activeElement;
    if (active && active.matches && active.matches('input, textarea, [contenteditable=""], [contenteditable="true"]')) {
      console.log('JellyQuest: leaving ' + active.tagName + ', keyboard closes');
      active.blur();
    }
  }
  window.addEventListener('pointerdown', function (event) {
    if (!isTextField(event.target)) leaveTextField();
  }, true);
  window.addEventListener('keydown', function (event) {
    var field = event.target;
    if (event.key === 'Enter' && field && field.matches && field.matches('input')) {
      setTimeout(function () { field.blur(); }, 50);
    }
  }, true);

  // Trace for diagnosing taps on the request button of search results
  window.addEventListener('click', function (event) {
    var button = event.target.closest && event.target.closest('.jellyseerr-request-button');
    if (button) console.log('JellyQuest: request button clicked (trusted=' + event.isTrusted + ')');
  }, true);

  // 3. Playback request. The audio and subtitle tracks chosen on the page travel in the body of
  //    the "PlaybackInfo" request, which the app cannot read when it answers that request. The
  //    body is handed to the app just before the request leaves.
  var PLAYBACK_INFO = /\/Items\/[0-9a-fA-F-]{32,36}\/PlaybackInfo/;
  function reportPlayback(url, body) {
    try {
      if (!window.JQBridge || typeof body !== 'string' || !PLAYBACK_INFO.test(String(url))) return;
      window.JQBridge.playbackInfo(String(url), body);
    } catch (e) { console.log('JellyQuest: playback body not reported: ' + e); }
  }
  if (window.fetch) {
    var realFetch = window.fetch;
    window.fetch = function (input, init) {
      try {
        var url = typeof input === 'string' ? input : (input && input.url);
        reportPlayback(url, init && init.body);
      } catch (e) { /* the request goes on regardless */ }
      return realFetch.apply(this, arguments);
    };
  }
  var realOpen = XMLHttpRequest.prototype.open;
  var realSend = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function (method, url) {
    this.__jqUrl = url;
    return realOpen.apply(this, arguments);
  };
  XMLHttpRequest.prototype.send = function (body) {
    reportPlayback(this.__jqUrl, body);
    return realSend.apply(this, arguments);
  };

  console.log('JellyQuest: page tweaks installed');
})();
