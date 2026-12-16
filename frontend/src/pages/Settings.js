import React, { useState } from 'react';
import { exportData, importData } from '../api';
import Notification from '../components/Notification';
import SyncCard, { useSyncStatus } from '../components/SyncCard';
import { useTheme } from '../theme';
import { nativeApp } from '../nativeApp';

const THEME_OPTIONS = [
  { id: 'system', label: 'System' },
  { id: 'light', label: 'Light' },
  { id: 'dark', label: 'Dark' },
];

function Settings() {
  const { theme, setTheme, resolved } = useTheme();
  const [notification, setNotification] = useState(null);
  const [importMode, setImportMode] = useState('merge');
  const [importFile, setImportFile] = useState(null);
  const [importing, setImporting] = useState(false);
  // Refreshed on a timer: the other HomeAPI may call, or a conflict turn up,
  // while this page is open. What an action here returns is shown at once.
  const [sync, setSync] = useSyncStatus(10000);

  const handleExport = async () => {
    try {
      const data = await exportData();
      const blob = new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `homeapi-export-${new Date().toISOString().slice(0, 10)}.json`;
      a.click();
      URL.revokeObjectURL(url);
      setNotification({ type: 'success', message: `Exported ${data.entries.length} entries` });
    } catch (err) {
      setNotification({ type: 'error', message: err.message });
    }
  };

  const handleImport = async (e) => {
    e.preventDefault();
    if (!importFile) return;
    setImporting(true);
    try {
      const text = await importFile.text();
      const parsed = JSON.parse(text);
      const payload = {
        entries: parsed.entries || parsed,
        mode: importMode,
      };
      const result = await importData(payload);
      setNotification({ type: 'success', message: `Imported: ${result.imported}, Skipped: ${result.skipped}, Errors: ${result.errors}` });
      setImportFile(null);
    } catch (err) {
      setNotification({ type: 'error', message: err.message });
    } finally {
      setImporting(false);
    }
  };

  const app = nativeApp();

  return (
    <>
      <Notification notification={notification} onClear={() => setNotification(null)} />
      <h1 className="page-title">Settings</h1>

      <div className="card">
        <h2 className="card__title">Appearance</h2>
        <p className="card__hint">
          Saved in this browser.{' '}
          {theme === 'system'
            ? `Following your system, which is currently ${resolved}.`
            : `Pinned to ${theme}, ignoring your system setting.`}
        </p>
        <div className="segmented" role="group" aria-label="Theme">
          {THEME_OPTIONS.map(option => (
            <button
              key={option.id}
              type="button"
              className={`btn btn--small${theme === option.id ? ' btn--active' : ''}`}
              aria-pressed={theme === option.id}
              onClick={() => setTheme(option.id)}
            >
              {option.label}
            </button>
          ))}
        </div>
      </div>

      {/* Only inside the Android app: its own settings (which server, or
          HomeAPI on the phone) live outside this page. */}
      {app && (
        <div className="card">
          <h2 className="card__title">This app</h2>
          <p className="card__hint">
            {app.mode === 'on_phone'
              ? 'HomeAPI is running on this phone. Choose whether other devices can reach it, or switch to a server elsewhere.'
              : 'Choose which HomeAPI server this app opens, or run HomeAPI on the phone itself.'}
          </p>
          <button type="button" className="btn" onClick={() => app.openSettings()}>App settings</button>
        </div>
      )}

      {/* Absent until the server has answered — and for good against one
          from before syncing, which has nothing to answer with. */}
      {sync && <SyncCard status={sync} onChange={setSync} />}

      <div className="card">
        <h2 className="card__title">Export Data</h2>
        <p className="card__hint">
          Download all entries as a JSON file for backup or migration.
        </p>
        <button className="btn btn--primary" onClick={handleExport}>Export Data</button>
      </div>

      <div className="card">
        <h2 className="card__title">Import Data</h2>
        <p className="card__hint">
          Import entries from a previously exported JSON file.
        </p>
        <form onSubmit={handleImport}>
          <div className="form-group">
            <label htmlFor="import-file">File</label>
            <input id="import-file" type="file" accept=".json" onChange={e => setImportFile(e.target.files[0])} />
          </div>
          <div className="form-group">
            <label htmlFor="import-mode">Import Mode</label>
            <select id="import-mode" value={importMode} onChange={e => setImportMode(e.target.value)}>
              <option value="merge">Merge (skip existing)</option>
              <option value="replace">Replace (overwrite existing)</option>
            </select>
          </div>
          <div className="form-actions">
            <button type="submit" className="btn btn--primary" disabled={!importFile || importing}>
              {importing ? 'Importing...' : 'Import'}
            </button>
          </div>
        </form>
      </div>
    </>
  );
}

export default Settings;
