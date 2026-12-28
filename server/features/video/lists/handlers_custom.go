package lists

import (
	"net/http"

	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/httpx"
)

// The custom-list routes (D-048). The service owns validation, ordering and
// paging; the user id comes from the session middleware.

func (h *Handler) getCustomLists(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	lists, err := h.svc.CustomLists(r.Context(), httpx.UserIDFrom(r.Context()), CustomListsParams{
		TargetType: q.Get("target_type"),
		TargetID:   q.Get("target_id"),
	})
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusOK, lists)
}

func (h *Handler) postCustomList(w http.ResponseWriter, r *http.Request) {
	var p common.CustomListParams
	if err := httpx.DecodeJSON(r, &p); err != nil {
		httpx.WriteError(w, http.StatusBadRequest, "invalid_body", err.Error())
		return
	}
	list, _, err := h.svc.CustomListCreate(r.Context(), httpx.UserIDFrom(r.Context()), p)
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusCreated, list)
}

func (h *Handler) getCustomList(w http.ResponseWriter, r *http.Request) {
	list, err := h.svc.CustomList(r.Context(), httpx.UserIDFrom(r.Context()), r.PathValue("id"))
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusOK, list)
}

func (h *Handler) putCustomList(w http.ResponseWriter, r *http.Request) {
	var p common.CustomListParams
	if err := httpx.DecodeJSON(r, &p); err != nil {
		httpx.WriteError(w, http.StatusBadRequest, "invalid_body", err.Error())
		return
	}
	list, err := h.svc.CustomListUpdate(r.Context(), httpx.UserIDFrom(r.Context()), r.PathValue("id"), p)
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusOK, list)
}

func (h *Handler) deleteCustomList(w http.ResponseWriter, r *http.Request) {
	if err := h.svc.CustomListDelete(r.Context(), httpx.UserIDFrom(r.Context()), r.PathValue("id")); err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (h *Handler) getCustomListItems(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	entries, err := h.svc.CustomListItems(r.Context(), httpx.UserIDFrom(r.Context()), r.PathValue("id"), CustomListItemsParams{
		Type:   q.Get("type"),
		Limit:  q.Get("limit"),
		Offset: q.Get("offset"),
	})
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusOK, entries)
}

func (h *Handler) postCustomListItem(w http.ResponseWriter, r *http.Request) {
	var p common.TrackParams
	if err := httpx.DecodeJSON(r, &p); err != nil {
		httpx.WriteError(w, http.StatusBadRequest, "invalid_body", err.Error())
		return
	}
	result, err := h.svc.CustomListAdd(r.Context(), httpx.UserIDFrom(r.Context()), r.PathValue("id"),
		common.CustomListItemParams{TrackParams: p})
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusOK, result)
}

func (h *Handler) deleteCustomListItem(w http.ResponseWriter, r *http.Request) {
	err := h.svc.CustomListRemove(r.Context(), httpx.UserIDFrom(r.Context()),
		r.PathValue("id"), r.PathValue("target_type"), r.PathValue("target_id"))
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// customListOrderBody is PUT /video/custom-lists/{id}/order: the list's items
// in their new order.
type customListOrderBody struct {
	Items []common.CustomListItemRef `json:"items"`
}

func (h *Handler) putCustomListOrder(w http.ResponseWriter, r *http.Request) {
	var body customListOrderBody
	if err := httpx.DecodeJSON(r, &body); err != nil {
		httpx.WriteError(w, http.StatusBadRequest, "invalid_body", err.Error())
		return
	}
	if err := h.svc.CustomListReorder(r.Context(), httpx.UserIDFrom(r.Context()), r.PathValue("id"), body.Items); err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
