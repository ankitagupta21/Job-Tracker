import { useEffect, useState } from "react";
import { useNavigate, useSearchParams } from "react-router-dom";
import { loadSampleData } from "../api/applicationApi";
import {
  connectGmail,
  disconnectGmail,
  getGmailStatus,
  syncGmail,
} from "../api/gmailApi";

const SCAN_OUTCOME_STYLES = {
  SUCCESS: "text-gray-500",
  SKIPPED: "text-gray-500",
  PAUSED: "text-amber-700",
  FAILED: "text-red-600",
};

const formatTime = (iso) =>
  new Date(iso).toLocaleString(undefined, {
    dateStyle: "medium",
    timeStyle: "short",
  });

export default function Settings() {
  const [searchParams, setSearchParams] = useSearchParams();
  const [status, setStatus] = useState({
    connected: false,
    email: null,
    state: "NOT_CONNECTED",
    scanning: false,
    lastScan: null,
  });
  const [loading, setLoading] = useState(true);
  const [demoMessage, setDemoMessage] = useState(null);
  const [demoLoading, setDemoLoading] = useState(false);
  const navigate = useNavigate();

  const gmailResult = searchParams.get("gmail");

  useEffect(() => {
    fetchStatus();
  }, []);

  useEffect(() => {
    if (gmailResult) {
      searchParams.delete("gmail");
      setSearchParams(searchParams, { replace: true });
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [gmailResult]);

  const fetchStatus = async ({ quiet = false } = {}) => {
    if (!quiet) setLoading(true);
    try {
      const res = await getGmailStatus();
      setStatus(res.data);
    } catch (err) {
      console.error(err);
    } finally {
      if (!quiet) setLoading(false);
    }
  };

  // While a scan runs (e.g. right after connecting), refresh every 3 seconds.
  useEffect(() => {
    if (!status.scanning) return;
    const timer = setInterval(() => fetchStatus({ quiet: true }), 3000);
    return () => clearInterval(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [status.scanning]);

  const handleSync = async () => {
    try {
      await syncGmail();
    } catch (err) {
      console.error(err);
    }
    fetchStatus({ quiet: true });
  };

  const handleDisconnect = async () => {
    if (!window.confirm("Disconnect Gmail?")) return;
    await disconnectGmail();
    fetchStatus();
  };

  const handleLoadSamples = async () => {
    setDemoLoading(true);
    setDemoMessage(null);
    try {
      const res = await loadSampleData();
      setDemoMessage(res.data.message);
      if (res.data.data?.created > 0) navigate("/");
    } catch (err) {
      console.error(err);
      setDemoMessage("Could not load sample data. Is the backend running?");
    } finally {
      setDemoLoading(false);
    }
  };

  const notConfigured =
    status.state === "NOT_CONFIGURED" || gmailResult === "no_credentials";

  return (
    <div className="max-w-2xl mx-auto px-6 py-8">
      <h1 className="text-xl font-bold text-gray-800 mb-6">Settings</h1>

      {gmailResult === "connected" && (
        <div className="mb-4 rounded-lg border border-green-200 bg-green-50 text-green-700 text-sm px-4 py-3">
          Gmail connected successfully.
        </div>
      )}
      {notConfigured && (
        <div className="mb-4 rounded-lg border border-amber-200 bg-amber-50 text-amber-800 text-sm px-4 py-3">
          <p className="font-medium">Gmail isn't set up yet.</p>
          <p className="mt-1">
            Connecting Gmail needs a Google OAuth client file at{" "}
            <code className="bg-amber-100 px-1 rounded">
              ~/.job-tracker/credentials.json
            </code>
            . See the "Connect Gmail" section of the README (about 5 minutes).
            You can use the app without Gmail by adding applications manually
            or loading sample data below.
          </p>
        </div>
      )}
      {status.state === "TOKEN_INVALID" && (
        <div className="mb-4 rounded-lg border border-amber-200 bg-amber-50 text-amber-800 text-sm px-4 py-3">
          Your Gmail connection has expired or was revoked. Disconnect and
          connect again to resume scanning.
        </div>
      )}
      {gmailResult === "error" && (
        <div className="mb-4 rounded-lg border border-red-200 bg-red-50 text-red-700 text-sm px-4 py-3">
          Something went wrong connecting Gmail. Please try again.
        </div>
      )}

      <div className="bg-white rounded-xl border border-gray-200 p-5">
        <div className="flex items-center justify-between">
          <div>
            <p className="font-medium text-gray-800">Gmail</p>
            <p className="text-sm text-gray-500 mt-1">
              {loading
                ? "Checking status..."
                : status.connected
                  ? `Connected as ${status.email || "unknown"}`
                  : status.state === "TOKEN_INVALID"
                    ? "Connection expired"
                    : "Not connected"}
            </p>
          </div>
          {!loading &&
            (status.connected || status.state === "TOKEN_INVALID" ? (
              <button
                onClick={handleDisconnect}
                className="text-sm font-medium px-4 py-2 rounded-lg border border-red-300 text-red-600 hover:bg-red-50 transition"
              >
                Disconnect
              </button>
            ) : (
              <button
                onClick={connectGmail}
                disabled={status.state === "NOT_CONFIGURED"}
                className="disabled:opacity-40 disabled:cursor-not-allowed bg-indigo-600 text-white text-sm font-medium px-4 py-2 rounded-lg hover:bg-indigo-700 transition"
              >
                Connect Gmail
              </button>
            ))}
        </div>

        {!loading && status.connected && (
          <div className="mt-4 pt-4 border-t border-gray-100 flex items-center justify-between gap-4">
            <div className="text-sm">
              {status.scanning ? (
                <p className="text-indigo-600">
                  Scanning your inbox... this can take a few minutes.
                </p>
              ) : status.lastScan ? (
                <>
                  <p className="text-gray-700">
                    Last scan: {formatTime(status.lastScan.finishedAt)}
                  </p>
                  <p className={SCAN_OUTCOME_STYLES[status.lastScan.outcome]}>
                    {status.lastScan.message}
                  </p>
                </>
              ) : (
                <p className="text-gray-500">
                  Inbox is scanned automatically every 30 minutes.
                </p>
              )}
            </div>
            <button
              onClick={handleSync}
              disabled={status.scanning}
              className="shrink-0 text-sm font-medium px-4 py-2 rounded-lg border border-indigo-300 text-indigo-700 hover:bg-indigo-50 transition disabled:opacity-50 disabled:cursor-not-allowed"
            >
              {status.scanning ? "Scanning..." : "Sync now"}
            </button>
          </div>
        )}
      </div>

      <div className="bg-white rounded-xl border border-gray-200 p-5 mt-4">
        <div className="flex items-center justify-between gap-4">
          <div>
            <p className="font-medium text-gray-800">Sample data</p>
            <p className="text-sm text-gray-500 mt-1">
              Explore the app with 18 realistic applications and status
              history. Only works while your tracker is empty.
            </p>
          </div>
          <button
            onClick={handleLoadSamples}
            disabled={demoLoading}
            className="shrink-0 text-sm font-medium px-4 py-2 rounded-lg border border-indigo-300 text-indigo-700 hover:bg-indigo-50 transition disabled:opacity-50"
          >
            {demoLoading ? "Loading..." : "Load sample data"}
          </button>
        </div>
        {demoMessage && (
          <p className="text-sm text-gray-600 mt-3">{demoMessage}</p>
        )}
      </div>
    </div>
  );
}
