const signIn = document.querySelector("#sign-in");
const dashboard = document.querySelector("#dashboard");
const connection = document.querySelector("#connection");
const loginForm = document.querySelector("#login-form");
const loginButton = document.querySelector("#login-button");
const loginError = document.querySelector("#login-error");
const dashboardFeedback = document.querySelector("#dashboard-feedback");
const deviceSections = document.querySelector("#device-sections");
const refreshButton = document.querySelector("#refresh");
const logoutButton = document.querySelector("#logout");
let currentSession = null;
let busy = false;

function element(tag, text, className) {
  const node = document.createElement(tag);
  if (text !== undefined) node.textContent = text;
  if (className) node.className = className;
  return node;
}

function feedback(node, text = "", error = false) {
  node.hidden = !text;
  node.textContent = text;
  node.classList.toggle("error", error);
}

async function request(path, { method = "GET", body } = {}) {
  let response;
  try {
    response = await fetch(path, {
      method,
      headers: body === undefined ? {} : { "Content-Type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
      cache: "no-store",
    });
  } catch {
    throw new Error("앱 서버에 연결할 수 없어요. 네트워크를 확인해 주세요.");
  }
  const result = await response.json().catch(() => ({}));
  if (!response.ok) {
    const error = new Error(result.message || "요청에 실패했어요. 잠시 뒤 다시 시도해 주세요.");
    error.code = result.code;
    if (error.code === "family") window.location.replace("/");
    throw error;
  }
  return result;
}

function setSession(session) {
  currentSession = session;
  signIn.hidden = Boolean(session);
  dashboard.hidden = !session;
  connection.classList.toggle("connected", Boolean(session));
  connection.replaceChildren(element("i"), session ? "sHome 연결됨" : "연결 대기");
  if (session) {
    const type = session.protocol === "mhps" ? "MHPS" : "레거시";
    document.querySelector("#account-type").textContent = `${type} 세대 · 조명과 난방의 동작을 확인하세요.`;
  } else {
    document.querySelector("#lights-list").replaceChildren();
    document.querySelector("#heat-list").replaceChildren();
    document.querySelector("#lights-count").textContent = "";
    document.querySelector("#heat-count").textContent = "";
  }
}

function handleSessionError(error) {
  if (error.code === "session" || error.code === "cloud_auth") {
    if (error.code === "session") setSession(null);
    feedback(currentSession ? dashboardFeedback : loginError, error.message, true);
  } else {
    feedback(dashboardFeedback, error.message, true);
  }
}

function setBusy(value) {
  busy = value;
  deviceSections.setAttribute("aria-busy", String(value));
  refreshButton.disabled = value;
  logoutButton.disabled = value;
  deviceSections.querySelectorAll("button, input").forEach((control) => {
    control.disabled = value;
  });
}

function deviceCard(device) {
  const card = element("article", undefined, "device-card");
  const row = element("div", undefined, "device-row");
  const info = element("div");
  info.append(element("h3", device.name, "device-name"));
  const detail = [];
  if (device.room && device.room !== device.name) detail.push(device.room);
  detail.push(device.on === null ? "전원 상태 확인 안 됨" : (device.on ? "켜짐" : "꺼짐"));
  if (device.kind === "heat" && device.current !== null) detail.push(`현재 ${device.current}°C`);
  info.append(element("p", detail.join(" · "), "device-status"));
  row.append(info);

  if (device.on === null) {
    for (const on of [true, false]) {
      row.append(powerButton(device, card, on));
    }
  } else {
    row.append(powerButton(device, card, !device.on));
  }
  card.append(row);

  if (device.kind === "heat") {
    const form = element("form", undefined, "device-temp");
    const input = element("input");
    input.id = `temperature-${device.id}`;
    input.type = "number";
    input.inputMode = "numeric";
    input.required = true;
    input.min = device.minimum;
    input.max = device.maximum;
    input.step = 1;
    input.placeholder = "°C";
    input.value = device.target ?? "";
    input.setAttribute("aria-label", `${device.name} 희망 온도(섭씨)`);
    const label = element("label", "희망 온도");
    label.htmlFor = input.id;
    const apply = element("button", "적용", "secondary");
    apply.type = "submit";
    apply.dataset.control = "temperature";
    form.addEventListener("submit", (event) => {
      event.preventDefault();
      sendControl(device, card, "temperature", input.valueAsNumber);
    });
    form.append(label, input, apply);
    card.append(form);
  }
  return card;
}

function powerButton(device, card, on) {
  const button = element("button", on ? "켜기" : "끄기", "device-power");
  button.type = "button";
  button.dataset.control = "power";
  button.dataset.on = String(device.on);
  button.setAttribute("aria-label", `${device.name} ${on ? "켜기" : "끄기"}`);
  button.addEventListener("click", () => sendControl(device, card, "power", on));
  return button;
}

function renderDevices(devices) {
  for (const [kind, section] of [["light", "lights"], ["heat", "heat"]]) {
    const title = kind === "light" ? "조명" : "난방";
    const list = document.querySelector(`#${section}-list`);
    const entries = devices.filter((device) => device.kind === kind);
    document.querySelector(`#${section}-count`).textContent = `${entries.length}대`;
    list.replaceChildren();
    for (const device of entries) list.append(deviceCard(device));
    if (!entries.length) list.append(element("p", `조회된 ${title} 기기가 없어요.`, "empty"));
  }
}

async function discover() {
  if (busy) return;
  setBusy(true);
  feedback(dashboardFeedback, "sHome에서 조명과 난방 상태를 읽고 있어요.");
  try {
    const result = await request("/api/devices");
    renderDevices(result.devices);
    if (result.partial) {
      feedback(dashboardFeedback, "일부 기기의 상태를 읽지 못했어요. 다시 조회하거나 직방 앱에서 상태를 확인해 주세요.", true);
    } else if (!result.devices.length) {
      feedback(dashboardFeedback, "로그인은 성공했지만 제어할 조명이나 난방 기기를 찾지 못했어요.");
    } else {
      feedback(dashboardFeedback, `기기 ${result.devices.length}대를 읽었습니다. 조명이나 난방을 하나씩 조작해 보세요.`);
    }
  } catch (error) {
    handleSessionError(error);
  } finally {
    setBusy(false);
  }
}

async function sendControl(device, card, action, value) {
  if (busy) return;
  let focusTarget = null;
  setBusy(true);
  feedback(dashboardFeedback, `${device.name}의 명령을 보내고 상태를 확인하고 있어요.`);
  try {
    const result = await request("/api/device", { method: "PUT", body: { id: device.id, action, value } });
    if (result.device) {
      const updated = deviceCard(result.device);
      card.replaceWith(updated);
      focusTarget = updated.querySelector(`[data-control="${action}"]`);
    } else {
      focusTarget = card.querySelector(`[data-control="${action}"]`);
    }
    if (result.confirmed) {
      feedback(dashboardFeedback, `${device.name} · sHome에서 반영을 확인했어요.`);
    } else {
      feedback(dashboardFeedback, `${device.name} · 명령을 보냈지만 반영이 확인되지 않았어요. 실제 기기를 보거나 새로고침해 주세요.`, true);
    }
  } catch (error) {
    handleSessionError(error);
    focusTarget = card.querySelector(`[data-control="${action}"]`);
  } finally {
    setBusy(false);
    focusTarget?.focus({ preventScroll: true });
  }
}

loginForm.addEventListener("submit", async (event) => {
  event.preventDefault();
  if (loginButton.disabled) return;
  const data = new FormData(loginForm);
  const password = document.querySelector("#password");
  loginButton.disabled = true;
  loginButton.textContent = "연결하는 중…";
  feedback(loginError);
  try {
    const session = await request("/api/login", {
      method: "POST",
      body: { username: data.get("username"), password: data.get("password") },
    });
    setSession(session);
    document.querySelector("#dashboard-title").focus();
    await discover();
  } catch (error) {
    feedback(loginError, error.message, true);
  } finally {
    password.value = "";
    loginButton.disabled = false;
    const arrow = element("span", "→");
    arrow.setAttribute("aria-hidden", "true");
    loginButton.replaceChildren("sHome 연결", arrow);
  }
});

refreshButton.addEventListener("click", discover);
logoutButton.addEventListener("click", async () => {
  if (busy) return;
  setBusy(true);
  try {
    await request("/api/logout", { method: "POST", body: {} });
    setSession(null);
    feedback(loginError);
    loginForm.elements.username.focus();
  } catch (error) {
    handleSessionError(error);
  } finally {
    setBusy(false);
  }
});

request("/api/session").then((session) => {
  setSession(session);
  return discover();
}).catch((error) => {
  if (error.code !== "session") feedback(loginError, error.message, true);
});


const familyInvite = document.querySelector("#family-invite");
const createInvite = document.querySelector("#create-invite");
const inviteDialog = document.querySelector("#invite-dialog");
const inviteMessage = document.querySelector("#invite-message");
const inviteFeedback = document.querySelector("#invite-feedback");
const copyInvite = document.querySelector("#copy-invite");

request("/api/family").then(result => {
  familyInvite.hidden = !result.canInvite;
}).catch(() => {});

createInvite.addEventListener("click", async () => {
  createInvite.disabled = true;
  inviteMessage.value = "";
  copyInvite.hidden = true;
  inviteFeedback.textContent = "초대 코드를 만들고 있어요.";
  inviteDialog.showModal();
  try {
    const { invite } = await request("/api/family/invites", { method: "POST", body: {} });
    inviteMessage.value = `우리집에 초대합니다. ${window.location.origin}/
초대 코드: ${invite}`;
    copyInvite.hidden = false;
    inviteFeedback.textContent = "";
  } catch (error) {
    inviteFeedback.textContent = error.message;
  } finally {
    createInvite.disabled = false;
  }
});

copyInvite.addEventListener("click", async () => {
  try {
    await navigator.clipboard.writeText(inviteMessage.value);
    inviteFeedback.textContent = "복사했어요. 가족에게 보내세요.";
  } catch {
    inviteMessage.select();
    inviteFeedback.textContent = "선택한 내용을 복사해 주세요.";
  }
});
