for (const tablist of document.querySelectorAll('.benchmark-tabs')) {
  const tabs = Array.from(tablist.querySelectorAll('[role=tab]'));
  const panels = tabs.map(tab => document.getElementById(tab.getAttribute('aria-controls')));

  panels.forEach((panel, index) => {
    panel.setAttribute('role', 'tabpanel');
    panel.setAttribute('aria-labelledby', tabs[index].id);
    panel.tabIndex = 0;
  });

  function select(index, updateUrl = false) {
    tabs.forEach((tab, position) => {
      const active = position === index;
      tab.setAttribute('aria-selected', String(active));
      tab.tabIndex = active ? 0 : -1;
      panels[position].hidden = !active;
    });
    const hash = '#' + panels[index].id;
    if (updateUrl && location.hash !== hash) history.pushState(null, '', hash);
  }

  function selectFromUrl() {
    const index = panels.findIndex(panel => '#' + panel.id === location.hash);
    if (index >= 0) select(index);
  }

  tabs.forEach((tab, index) => {
    tab.addEventListener('click', () => select(index, true));
    tab.addEventListener('keydown', event => {
      const next = {
        ArrowLeft: (index + tabs.length - 1) % tabs.length,
        ArrowRight: (index + 1) % tabs.length,
        Home: 0,
        End: tabs.length - 1
      }[event.key];
      if (next === undefined) return;
      event.preventDefault();
      select(next, true);
      tabs[next].focus();
    });
  });
  window.addEventListener('hashchange', selectFromUrl);
  select(0);
  selectFromUrl();
  tablist.hidden = false;
}
